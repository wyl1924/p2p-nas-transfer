import Foundation

protocol WebRTCSessionListener: AnyObject {
    func webRTCSessionDidChangeConnectionState(_ state: String)
    func webRTCSessionDidChangeIceState(_ state: String)
    func webRTCSessionDidOpenChannel()
    func webRTCSessionDidCloseChannel()
    func webRTCSessionDidReceiveJSON(_ message: String)
    func webRTCSessionDidReceiveBinary(_ data: Data)
    func webRTCSessionDidFail(message: String)
}

protocol WebRTCSessionProtocol: AnyObject {
    var listener: WebRTCSessionListener? { get set }
    func createOffer() async throws -> SessionDescriptionPayload
    func acceptOffer(_ payload: SessionDescriptionPayload) async throws -> SessionDescriptionPayload
    func acceptAnswer(_ payload: SessionDescriptionPayload) throws
    func sendJSON(_ message: String) throws
    func sendBinary(_ data: Data) throws
    func isChannelOpen() -> Bool
    func bufferedAmount() -> UInt64
    func waitForChannelOpen(timeoutMs: UInt64) async throws
    func waitForBufferedAmountLow(limitBytes: UInt64, timeoutMs: UInt64) async throws
    func close()
    func getConnectionDiagnosticsSnapshot() -> ConnectionDiagnosticsSnapshot
}

protocol WebRTCSessionFactoryProtocol {
    func makeSession(iceServers: [IceServer], lanOnly: Bool) -> WebRTCSessionProtocol
}

struct DefaultWebRTCSessionFactory: WebRTCSessionFactoryProtocol {
    func makeSession(iceServers: [IceServer], lanOnly: Bool) -> WebRTCSessionProtocol {
        #if canImport(WebRTC)
        NativeWebRTCSession(iceServers: iceServers, lanOnly: lanOnly)
        #else
        StubWebRTCSession()
        #endif
    }
}

final class StubWebRTCSession: WebRTCSessionProtocol {
    weak var listener: WebRTCSessionListener?

    func createOffer() async throws -> SessionDescriptionPayload { throw WebRTCUnavailableError.frameworkMissing }
    func acceptOffer(_ payload: SessionDescriptionPayload) async throws -> SessionDescriptionPayload { throw WebRTCUnavailableError.frameworkMissing }
    func acceptAnswer(_ payload: SessionDescriptionPayload) throws { throw WebRTCUnavailableError.frameworkMissing }
    func sendJSON(_ message: String) throws { throw WebRTCUnavailableError.frameworkMissing }
    func sendBinary(_ data: Data) throws { throw WebRTCUnavailableError.frameworkMissing }
    func isChannelOpen() -> Bool { false }
    func bufferedAmount() -> UInt64 { 0 }
    func waitForChannelOpen(timeoutMs: UInt64 = 15_000) async throws { throw WebRTCUnavailableError.frameworkMissing }
    func waitForBufferedAmountLow(limitBytes: UInt64 = 128 * 1024, timeoutMs: UInt64 = 10_000) async throws { throw WebRTCUnavailableError.frameworkMissing }
    func close() {}
    func getConnectionDiagnosticsSnapshot() -> ConnectionDiagnosticsSnapshot { .init() }
}

enum WebRTCUnavailableError: Error, LocalizedError {
    case frameworkMissing

    var errorDescription: String? {
        "当前工程还没有接入 WebRTC XCFramework"
    }
}

#if canImport(WebRTC)
import WebRTC

final class NativeWebRTCSession: NSObject, WebRTCSessionProtocol {
    weak var listener: WebRTCSessionListener?

    private let peerConnectionFactory: RTCPeerConnectionFactory
    private let peerConnection: RTCPeerConnection
    private var controlChannel: RTCDataChannel?

    init(iceServers: [IceServer], lanOnly: Bool) {
        RTCInitializeSSL()
        let encoderFactory = RTCDefaultVideoEncoderFactory()
        let decoderFactory = RTCDefaultVideoDecoderFactory()
        self.peerConnectionFactory = RTCPeerConnectionFactory(encoderFactory: encoderFactory, decoderFactory: decoderFactory)
        let config = RTCConfiguration()
        if !lanOnly {
            config.iceServers = iceServers.map { RTCIceServer(urlStrings: $0.urls) }
        }
        config.sdpSemantics = .unifiedPlan
        self.peerConnection = peerConnectionFactory.peerConnection(with: config, constraints: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil), delegate: nil)
        super.init()
        self.peerConnection.delegate = self
    }

    func createOffer() async throws -> SessionDescriptionPayload {
        let config = RTCDataChannelConfiguration()
        config.isOrdered = true
        controlChannel = peerConnection.dataChannel(forLabel: "control", configuration: config)
        controlChannel?.delegate = self
        let description = try await createLocalDescription(.offer)
        try await waitForICEGatheringComplete()
        return SessionDescriptionPayload(sdp: description.sdp)
    }

    func acceptOffer(_ payload: SessionDescriptionPayload) async throws -> SessionDescriptionPayload {
        try await setRemoteDescription(RTCSessionDescription(type: .offer, sdp: payload.sdp))
        let description = try await createLocalDescription(.answer)
        try await waitForICEGatheringComplete()
        return SessionDescriptionPayload(sdp: description.sdp)
    }

    func acceptAnswer(_ payload: SessionDescriptionPayload) throws {
        Task {
            try await setRemoteDescription(RTCSessionDescription(type: .answer, sdp: payload.sdp))
        }
    }

    func sendJSON(_ message: String) throws {
        guard let controlChannel, controlChannel.readyState == .open else {
            throw WebRTCUnavailableError.frameworkMissing
        }
        let data = message.data(using: .utf8) ?? Data()
        controlChannel.sendData(RTCDataBuffer(data: data, isBinary: false))
    }

    func sendBinary(_ data: Data) throws {
        guard let controlChannel, controlChannel.readyState == .open else {
            throw WebRTCUnavailableError.frameworkMissing
        }
        controlChannel.sendData(RTCDataBuffer(data: data, isBinary: true))
    }

    func isChannelOpen() -> Bool { controlChannel?.readyState == .open }
    func bufferedAmount() -> UInt64 { controlChannel?.bufferedAmount ?? 0 }

    func waitForChannelOpen(timeoutMs: UInt64) async throws {
        let startedAt = Date()
        while !isChannelOpen() {
            if Date().timeIntervalSince(startedAt) * 1000 > Double(timeoutMs) {
                throw SignalingClientError.connectionTimeout
            }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
    }

    func waitForBufferedAmountLow(limitBytes: UInt64, timeoutMs: UInt64) async throws {
        let startedAt = Date()
        while bufferedAmount() > limitBytes {
            if Date().timeIntervalSince(startedAt) * 1000 > Double(timeoutMs) {
                throw SignalingClientError.connectionTimeout
            }
            try await Task.sleep(nanoseconds: 16_000_000)
        }
    }

    func close() {
        controlChannel?.close()
        peerConnection.close()
    }

    func getConnectionDiagnosticsSnapshot() -> ConnectionDiagnosticsSnapshot {
        let localTypes = summarizeCandidateTypes(from: peerConnection.localDescription?.sdp ?? "")
        let remoteTypes = summarizeCandidateTypes(from: peerConnection.remoteDescription?.sdp ?? "")
        return ConnectionDiagnosticsSnapshot(
            route: inferConnectionRoute(localType: localTypes.first ?? "", remoteType: remoteTypes.first ?? ""),
            localCandidateType: localTypes.first ?? "",
            remoteCandidateType: remoteTypes.first ?? "",
            observedLocalCandidateTypes: localTypes,
            observedRemoteCandidateTypes: remoteTypes
        )
    }

    private func createLocalDescription(_ type: RTCSdpType) async throws -> RTCSessionDescription {
        try await withCheckedThrowingContinuation { continuation in
            peerConnection.offer(for: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)) { description, error in
                if type == .answer {
                    self.peerConnection.answer(for: RTCMediaConstraints(mandatoryConstraints: nil, optionalConstraints: nil)) { answer, answerError in
                        if let answer {
                            self.peerConnection.setLocalDescription(answer) { localError in
                                if let error = localError ?? answerError {
                                    continuation.resume(throwing: error)
                                } else {
                                    continuation.resume(returning: answer)
                                }
                            }
                        } else {
                            continuation.resume(throwing: answerError ?? WebRTCUnavailableError.frameworkMissing)
                        }
                    }
                    return
                }

                if let description {
                    self.peerConnection.setLocalDescription(description) { localError in
                        if let error = localError ?? error {
                            continuation.resume(throwing: error)
                        } else {
                            continuation.resume(returning: description)
                        }
                    }
                } else {
                    continuation.resume(throwing: error ?? WebRTCUnavailableError.frameworkMissing)
                }
            }
        }
    }

    private func setRemoteDescription(_ description: RTCSessionDescription) async throws {
        try await withCheckedThrowingContinuation { continuation in
            peerConnection.setRemoteDescription(description) { error in
                if let error {
                    continuation.resume(throwing: error)
                } else {
                    continuation.resume()
                }
            }
        }
    }

    private func waitForICEGatheringComplete(timeoutMs: UInt64 = 15_000) async throws {
        let startedAt = Date()
        while peerConnection.iceGatheringState != .complete {
            if Date().timeIntervalSince(startedAt) * 1000 > Double(timeoutMs) {
                throw SignalingClientError.connectionTimeout
            }
            try await Task.sleep(nanoseconds: 20_000_000)
        }
    }

    private func summarizeCandidateTypes(from sdp: String) -> [String] {
        Array(Set(sdp.split(separator: "\n").compactMap { line in
            let value = String(line)
            guard value.contains("a=candidate:") else { return nil }
            return value.components(separatedBy: " typ ").dropFirst().first?.components(separatedBy: " ").first
        })).sorted()
    }

    private func inferConnectionRoute(localType: String, remoteType: String) -> String {
        if localType == "host", remoteType == "host" { return "lan_host" }
        if ["srflx", "prflx"].contains(localType) || ["srflx", "prflx"].contains(remoteType) { return "public_p2p" }
        if localType == "relay" || remoteType == "relay" { return "relay" }
        return "unknown"
    }
}

extension NativeWebRTCSession: RTCPeerConnectionDelegate {
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange stateChanged: RTCSignalingState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didAdd stream: RTCMediaStream) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove stream: RTCMediaStream) {}
    func peerConnectionShouldNegotiate(_ peerConnection: RTCPeerConnection) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceConnectionState) { listener?.webRTCSessionDidChangeIceState("\(newState)") }
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCIceGatheringState) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didGenerate candidate: RTCIceCandidate) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didRemove candidates: [RTCIceCandidate]) {}
    func peerConnection(_ peerConnection: RTCPeerConnection, didOpen dataChannel: RTCDataChannel) { controlChannel = dataChannel; controlChannel?.delegate = self }
    func peerConnection(_ peerConnection: RTCPeerConnection, didChange newState: RTCPeerConnectionState) { listener?.webRTCSessionDidChangeConnectionState("\(newState)") }
}

extension NativeWebRTCSession: RTCDataChannelDelegate {
    func dataChannelDidChangeState(_ dataChannel: RTCDataChannel) {
        switch dataChannel.readyState {
        case .open:
            listener?.webRTCSessionDidOpenChannel()
        case .closed:
            listener?.webRTCSessionDidCloseChannel()
        default:
            break
        }
    }

    func dataChannel(_ dataChannel: RTCDataChannel, didReceiveMessageWith buffer: RTCDataBuffer) {
        if buffer.isBinary {
            listener?.webRTCSessionDidReceiveBinary(buffer.data)
        } else {
            listener?.webRTCSessionDidReceiveJSON(String(decoding: buffer.data, as: UTF8.self))
        }
    }
}
#endif
