import Foundation

struct RoomInvitePayload: Equatable {
    let roomID: String
    let signalURL: String
}

struct LanPairingSession: Equatable {
    let pairingToken: String
    let pairingCode: String
    let expiresAt: Int64
}

struct DiscoveryAnnouncement: Codable, Equatable {
    let kind: String
    let protocolVersion: Int
    let peerID: String
    let deviceName: String
    let signalPort: Int
    let pairingToken: String
    let pairingCode: String
    let expiresAt: Int64
    let announcedAt: Int64

    enum CodingKeys: String, CodingKey {
        case kind
        case protocolVersion
        case peerID = "peerId"
        case deviceName
        case signalPort
        case pairingToken
        case pairingCode
        case expiresAt
        case announcedAt
    }

    init(
        kind: String = "announce",
        protocolVersion: Int = 1,
        peerID: String,
        deviceName: String,
        signalPort: Int,
        pairingToken: String,
        pairingCode: String,
        expiresAt: Int64,
        announcedAt: Int64
    ) {
        self.kind = kind
        self.protocolVersion = protocolVersion
        self.peerID = peerID
        self.deviceName = deviceName
        self.signalPort = signalPort
        self.pairingToken = pairingToken
        self.pairingCode = pairingCode
        self.expiresAt = expiresAt
        self.announcedAt = announcedAt
    }
}

enum ProtocolFormats {
    private static let roomCodeRegex = try! NSRegularExpression(pattern: #"^[0-9]{6}$"#)
    private static let pairingCodeRegex = try! NSRegularExpression(pattern: #"^[0-9]{4}$"#)

    static func normalizeRoomCode(_ value: String?) -> String {
        (value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func isValidRoomCode(_ value: String?) -> Bool {
        let roomCode = normalizeRoomCode(value)
        let range = NSRange(location: 0, length: roomCode.utf16.count)
        return roomCodeRegex.firstMatch(in: roomCode, range: range) != nil
    }

    static func normalizeSignalURL(_ value: String?) -> String {
        let raw = (value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else { return "" }
        if raw.hasPrefix("ws://") || raw.hasPrefix("wss://") {
            return raw
        }
        if raw.hasPrefix("http://") {
            return "ws://\(raw.dropFirst("http://".count))"
        }
        if raw.hasPrefix("https://") {
            return "wss://\(raw.dropFirst("https://".count))"
        }
        return "ws://\(raw)"
    }

    static func normalizeTransferRelativePath(_ value: String?, fallbackName: String = "") -> String {
        let normalized = (value ?? "")
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "\\", with: "/")
            .replacingOccurrences(of: #"^\./+"#, with: "", options: .regularExpression)
        let segments = normalized
            .split(separator: "/")
            .map { String($0).trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && $0 != "." && $0 != ".." }
        if !segments.isEmpty {
            return segments.joined(separator: "/")
        }
        return fallbackName
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "\\", with: "/")
            .split(separator: "/")
            .map(String.init)
            .filter { !$0.isEmpty }
            .joined(separator: "/")
    }

    static func createRoomInvitePayload(roomID: String, signalURL: String) throws -> String {
        let normalizedRoomCode = normalizeRoomCode(roomID)
        guard isValidRoomCode(normalizedRoomCode) else {
            throw ProtocolError.invalidRoomCode
        }
        let normalizedSignalURL = normalizeSignalURL(signalURL)
        guard !normalizedSignalURL.isEmpty else {
            throw ProtocolError.invalidSignalURL
        }
        var components = URLComponents()
        components.scheme = "p2p"
        components.host = "join"
        components.queryItems = [
            URLQueryItem(name: "room", value: normalizedRoomCode),
            URLQueryItem(name: "signal", value: normalizedSignalURL)
        ]
        return components.string ?? "\(P2PProtocol.roomInviteURIPrefix)?room=\(normalizedRoomCode)&signal=\(normalizedSignalURL)"
    }

    static func parseRoomInvitePayload(_ value: String?) throws -> RoomInvitePayload {
        let raw = (value ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !raw.isEmpty else { throw ProtocolError.invalidInvitePayload }
        if isValidRoomCode(raw) {
            return RoomInvitePayload(roomID: normalizeRoomCode(raw), signalURL: "")
        }
        guard raw.hasPrefix("\(P2PProtocol.roomInviteURIPrefix)?"),
              let components = URLComponents(string: raw)
        else {
            throw ProtocolError.invalidInvitePayload
        }
        let roomID = normalizeRoomCode(components.queryItems?.first(where: { $0.name == "room" })?.value)
        let signalURL = normalizeSignalURL(components.queryItems?.first(where: { $0.name == "signal" })?.value)
        guard isValidRoomCode(roomID), !signalURL.isEmpty else {
            throw ProtocolError.invalidInvitePayload
        }
        return RoomInvitePayload(roomID: roomID, signalURL: signalURL)
    }

    static func generatePairingToken() -> String {
        let bytes = (0..<16).map { _ in UInt8.random(in: 0...255) }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    static func generatePairingCode() -> String {
        String(Int.random(in: 0..<10_000)).leftPadding(toLength: 4, withPad: "0")
    }

    static func createLanPairingSession(
        pairingToken: String = generatePairingToken(),
        pairingCode: String = generatePairingCode(),
        ttlMs: Int64 = Int64(P2PProtocol.lanPairingSessionTTLms),
        now: Int64 = Self.nowMs()
    ) throws -> LanPairingSession {
        guard !pairingToken.isEmpty else { throw ProtocolError.invalidPairingToken }
        let range = NSRange(location: 0, length: pairingCode.utf16.count)
        guard pairingCodeRegex.firstMatch(in: pairingCode, range: range) != nil else {
            throw ProtocolError.invalidPairingCode
        }
        guard ttlMs > 0 else { throw ProtocolError.invalidTTL }
        return LanPairingSession(
            pairingToken: pairingToken,
            pairingCode: pairingCode,
            expiresAt: now + ttlMs
        )
    }

    static func isLanPairingSessionExpired(expiresAt: Int64, now: Int64 = nowMs()) -> Bool {
        expiresAt > 0 && expiresAt <= now
    }

    static func createDiscoveryAnnouncement(
        peerID: String,
        deviceName: String,
        signalPort: Int,
        pairingToken: String,
        pairingCode: String,
        expiresAt: Int64,
        protocolVersion: Int = 1,
        announcedAt: Int64 = nowMs()
    ) throws -> DiscoveryAnnouncement {
        guard !peerID.isEmpty else { throw ProtocolError.invalidPeerID }
        guard !deviceName.isEmpty else { throw ProtocolError.invalidDeviceName }
        guard signalPort > 0 else { throw ProtocolError.invalidSignalPort }
        guard expiresAt > 0 else { throw ProtocolError.invalidExpiresAt }
        return DiscoveryAnnouncement(
            protocolVersion: protocolVersion,
            peerID: peerID,
            deviceName: deviceName,
            signalPort: signalPort,
            pairingToken: pairingToken,
            pairingCode: pairingCode,
            expiresAt: expiresAt,
            announcedAt: announcedAt
        )
    }

    static func encodeDiscoveryAnnouncement(_ announcement: DiscoveryAnnouncement) throws -> String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.withoutEscapingSlashes]
        let data = try encoder.encode(announcement)
        return String(decoding: data, as: UTF8.self)
    }

    static func parseDiscoveryAnnouncement(_ rawValue: String) throws -> DiscoveryAnnouncement {
        let data = Data(rawValue.utf8)
        let decoder = JSONDecoder()
        let announcement = try decoder.decode(DiscoveryAnnouncement.self, from: data)
        guard announcement.kind == "announce",
              !announcement.peerID.isEmpty,
              !announcement.deviceName.isEmpty
        else {
            throw ProtocolError.invalidDiscoveryAnnouncement
        }
        return announcement
    }

    static func nowMs() -> Int64 {
        Int64(Date().timeIntervalSince1970 * 1_000)
    }

    enum ProtocolError: Error, LocalizedError {
        case invalidRoomCode
        case invalidSignalURL
        case invalidInvitePayload
        case invalidPairingToken
        case invalidPairingCode
        case invalidTTL
        case invalidPeerID
        case invalidDeviceName
        case invalidSignalPort
        case invalidExpiresAt
        case invalidDiscoveryAnnouncement

        var errorDescription: String? {
            switch self {
            case .invalidRoomCode:
                "roomId must be a 6 digit code"
            case .invalidSignalURL:
                "signalURL is required"
            case .invalidInvitePayload:
                "invite payload format is invalid"
            case .invalidPairingToken:
                "pairingToken is required"
            case .invalidPairingCode:
                "pairingCode must be a 4 digit code"
            case .invalidTTL:
                "ttlMs must be positive"
            case .invalidPeerID:
                "peerID is required"
            case .invalidDeviceName:
                "deviceName is required"
            case .invalidSignalPort:
                "signalPort must be positive"
            case .invalidExpiresAt:
                "expiresAt must be positive"
            case .invalidDiscoveryAnnouncement:
                "discovery message is invalid"
            }
        }
    }
}

private extension String {
    func leftPadding(toLength: Int, withPad character: Character) -> String {
        guard count < toLength else { return self }
        return String(repeating: String(character), count: toLength - count) + self
    }
}
