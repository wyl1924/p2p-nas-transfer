import Darwin
import Foundation

protocol LanDiscoveryServiceListener: AnyObject {
    func lanDiscoveryServiceDidUpdatePeers(_ peers: [LanDiscoveredPeer])
    func lanDiscoveryServiceDidFail(message: String)
}

final class LanDiscoveryService {
    weak var listener: LanDiscoveryServiceListener?

    private let peerID: String
    private let queue = DispatchQueue(label: "p2p.transfer.ios.lan.discovery")
    private var socketFD: Int32 = -1
    private var readSource: DispatchSourceRead?
    private var announceTimer: DispatchSourceTimer?
    private var pruneTimer: DispatchSourceTimer?
    private var metadata: Metadata?
    private var peers: [String: LanDiscoveredPeer] = [:]

    private struct Metadata {
        let deviceName: String
        let signalPort: Int
        let pairingToken: String
        let pairingCode: String
        let expiresAt: Int64
    }

    init(peerID: String) {
        self.peerID = peerID
    }

    func start(
        deviceName: String,
        signalPort: Int,
        pairingToken: String,
        pairingCode: String,
        expiresAt: Int64
    ) throws {
        try sync {
            metadata = Metadata(
                deviceName: deviceName,
                signalPort: signalPort,
                pairingToken: pairingToken,
                pairingCode: pairingCode,
                expiresAt: expiresAt
            )

            if socketFD >= 0 {
                try announceNowLocked()
                return
            }

            let fd = try makeSocket()
            socketFD = fd

            let source = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)
            source.setEventHandler { [weak self] in
                self?.receivePacket()
            }
            source.setCancelHandler { [weak self] in
                guard let self else { return }
                if self.socketFD >= 0 {
                    Darwin.close(self.socketFD)
                    self.socketFD = -1
                }
            }
            readSource = source
            source.resume()

            let announceTimer = DispatchSource.makeTimerSource(queue: queue)
            announceTimer.schedule(deadline: .now(), repeating: .milliseconds(Int(P2PProtocol.discoveryAnnounceIntervalMs)))
            announceTimer.setEventHandler { [weak self] in
                do {
                    try self?.announceNowLocked()
                } catch {
                    self?.listener?.lanDiscoveryServiceDidFail(message: "局域网广播发送失败：\(error.localizedDescription)")
                }
            }
            announceTimer.resume()
            self.announceTimer = announceTimer

            let pruneTimer = DispatchSource.makeTimerSource(queue: queue)
            pruneTimer.schedule(deadline: .now() + .seconds(1), repeating: .seconds(1))
            pruneTimer.setEventHandler { [weak self] in
                self?.prunePeersLocked()
            }
            pruneTimer.resume()
            self.pruneTimer = pruneTimer

            try announceNowLocked()
        }
    }

    func stop() {
        sync {
            announceTimer?.cancel()
            announceTimer = nil
            pruneTimer?.cancel()
            pruneTimer = nil
            readSource?.cancel()
            readSource = nil
            if socketFD >= 0 {
                Darwin.close(socketFD)
                socketFD = -1
            }
            peers.removeAll()
            listener?.lanDiscoveryServiceDidUpdatePeers([])
        }
    }

    func listPeers() -> [LanDiscoveredPeer] {
        sync {
            sortedPeersLocked()
        }
    }

    func announceNow() throws {
        try sync {
            try announceNowLocked()
        }
    }

    private func makeSocket() throws -> Int32 {
        let fd = Darwin.socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else {
            throw POSIXError(.ENOTSOCK)
        }

        var reuse: Int32 = 1
        guard setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, socklen_t(MemoryLayout<Int32>.size)) == 0 else {
            Darwin.close(fd)
            throw POSIXError(.EINVAL)
        }

        var ttl: UInt8 = 1
        _ = setsockopt(fd, IPPROTO_IP, IP_MULTICAST_TTL, &ttl, socklen_t(MemoryLayout<UInt8>.size))
        var loop: UInt8 = 1
        _ = setsockopt(fd, IPPROTO_IP, IP_MULTICAST_LOOP, &loop, socklen_t(MemoryLayout<UInt8>.size))

        var address = sockaddr_in()
        address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        address.sin_family = sa_family_t(AF_INET)
        address.sin_port = in_port_t(P2PProtocol.discoveryPort).bigEndian
        address.sin_addr = in_addr(s_addr: INADDR_ANY.bigEndian)

        let bindResult = withUnsafePointer(to: &address) {
            $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                Darwin.bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            }
        }
        guard bindResult == 0 else {
            Darwin.close(fd)
            throw POSIXError(.EADDRINUSE)
        }

        var membership = ip_mreq(
            imr_multiaddr: in_addr(s_addr: inet_addr(P2PProtocol.discoveryMulticastAddress)),
            imr_interface: in_addr(s_addr: INADDR_ANY.bigEndian)
        )
        let joinResult = withUnsafePointer(to: &membership) {
            setsockopt(fd, IPPROTO_IP, IP_ADD_MEMBERSHIP, $0, socklen_t(MemoryLayout<ip_mreq>.size))
        }
        guard joinResult == 0 else {
            Darwin.close(fd)
            throw POSIXError(.ENETDOWN)
        }

        return fd
    }

    private func announceNowLocked() throws {
        guard socketFD >= 0, let metadata else { return }

        let announcement = try ProtocolFormats.createDiscoveryAnnouncement(
            peerID: peerID,
            deviceName: metadata.deviceName,
            signalPort: metadata.signalPort,
            pairingToken: metadata.pairingToken,
            pairingCode: metadata.pairingCode,
            expiresAt: metadata.expiresAt
        )
        let payload = try ProtocolFormats.encodeDiscoveryAnnouncement(announcement)
        let data = Data(payload.utf8)

        var destination = sockaddr_in()
        destination.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
        destination.sin_family = sa_family_t(AF_INET)
        destination.sin_port = in_port_t(P2PProtocol.discoveryPort).bigEndian
        destination.sin_addr = in_addr(s_addr: inet_addr(P2PProtocol.discoveryMulticastAddress))

        let sent = data.withUnsafeBytes { rawBuffer in
            withUnsafePointer(to: &destination) {
                $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { addressPointer in
                    Darwin.sendto(
                        socketFD,
                        rawBuffer.baseAddress,
                        rawBuffer.count,
                        0,
                        addressPointer,
                        socklen_t(MemoryLayout<sockaddr_in>.size)
                    )
                }
            }
        }

        guard sent >= 0 else {
            throw POSIXError(.EIO)
        }
    }

    private func receivePacket() {
        guard socketFD >= 0 else { return }

        var buffer = [UInt8](repeating: 0, count: 4 * 1024)
        var remoteAddress = sockaddr_in()
        var remoteLength = socklen_t(MemoryLayout<sockaddr_in>.size)

        let count = buffer.withUnsafeMutableBytes { rawBuffer in
            withUnsafeMutablePointer(to: &remoteAddress) { remotePointer in
                remotePointer.withMemoryRebound(to: sockaddr.self, capacity: 1) { addressPointer in
                    Darwin.recvfrom(
                        socketFD,
                        rawBuffer.baseAddress,
                        rawBuffer.count,
                        0,
                        addressPointer,
                        &remoteLength
                    )
                }
            }
        }

        guard count > 0 else { return }

        do {
            let message = String(decoding: buffer.prefix(count), as: UTF8.self)
            let announcement = try ProtocolFormats.parseDiscoveryAnnouncement(message)
            guard announcement.peerID != peerID else { return }

            let address = string(from: remoteAddress.sin_addr)
            let peer = LanDiscoveredPeer(
                peerID: announcement.peerID,
                deviceName: announcement.deviceName,
                signalPort: announcement.signalPort,
                pairingToken: announcement.pairingToken,
                pairingCode: announcement.pairingCode,
                expiresAt: announcement.expiresAt,
                address: address,
                lastSeenAt: ProtocolFormats.nowMs()
            )
            peers[announcement.peerID] = peer
            listener?.lanDiscoveryServiceDidUpdatePeers(sortedPeersLocked())
        } catch {
            listener?.lanDiscoveryServiceDidFail(message: "局域网发现报文解析失败：\(error.localizedDescription)")
        }
    }

    private func prunePeersLocked() {
        let now = ProtocolFormats.nowMs()
        let originalCount = peers.count
        peers = peers.filter { _, peer in
            now - peer.lastSeenAt <= Int64(P2PProtocol.discoveryPeerTTLms)
        }
        if peers.count != originalCount {
            listener?.lanDiscoveryServiceDidUpdatePeers(sortedPeersLocked())
        }
    }

    private func sortedPeersLocked() -> [LanDiscoveredPeer] {
        peers.values.sorted { $0.deviceName.localizedCaseInsensitiveCompare($1.deviceName) == .orderedAscending }
    }

    private func string(from address: in_addr) -> String {
        var address = address
        var buffer = [CChar](repeating: 0, count: Int(INET_ADDRSTRLEN))
        let result = inet_ntop(AF_INET, &address, &buffer, socklen_t(buffer.count))
        guard result != nil else { return "" }
        return String(cString: buffer)
    }

    private func sync<T>(_ body: () throws -> T) rethrows -> T {
        try queue.sync(execute: body)
    }
}
