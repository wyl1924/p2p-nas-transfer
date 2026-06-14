import Foundation

struct SignalEnvelope<Payload: Encodable>: Encodable {
    let type: MessageType
    let payload: Payload
}

struct IceServer: Codable, Equatable {
    let urls: [String]
}

struct CreateRoomPayload: Codable, Equatable {
    let deviceName: String?
}

struct JoinRoomPayload: Codable, Equatable {
    let roomID: String

    enum CodingKeys: String, CodingKey {
        case roomID = "roomId"
    }
}

struct SessionDescriptionPayload: Codable, Equatable {
    let sdp: String
}

struct IceCandidatePayload: Codable, Equatable {
    let candidate: String
    let sdpMid: String?
    let sdpMLineIndex: Int?
}

struct RoomCreatedPayload: Codable, Equatable {
    let roomID: String
    let clientID: String
    let iceServers: [IceServer]
    let expiresAt: Int64

    enum CodingKeys: String, CodingKey {
        case roomID = "roomId"
        case clientID = "clientId"
        case iceServers
        case expiresAt
    }
}

struct RoomJoinedPayload: Codable, Equatable {
    let roomID: String
    let clientID: String
    let iceServers: [IceServer]
    let expiresAt: Int64

    enum CodingKeys: String, CodingKey {
        case roomID = "roomId"
        case clientID = "clientId"
        case iceServers
        case expiresAt
    }
}

struct PeerJoinedPayload: Codable, Equatable {
    let roomID: String
    let peerClientID: String

    enum CodingKeys: String, CodingKey {
        case roomID = "roomId"
        case peerClientID = "peerClientId"
    }
}

struct PeerLeftPayload: Codable, Equatable {
    let roomID: String
    let clientID: String
    let roomClosed: Bool

    enum CodingKeys: String, CodingKey {
        case roomID = "roomId"
        case clientID = "clientId"
        case roomClosed
    }
}

struct ErrorPayload: Codable, Equatable {
    let code: String
    let message: String
}

struct HealthResponse: Codable, Equatable {
    let status: String
}

struct VersionResponse: Codable, Equatable {
    let version: String
}

struct IceConfigResponse: Codable, Equatable {
    let iceServers: [IceServer]
}

enum SignalServerEvent: Equatable {
    case roomCreated(RoomCreatedPayload)
    case roomJoined(RoomJoinedPayload)
    case peerJoined(PeerJoinedPayload)
    case offer(SessionDescriptionPayload)
    case answer(SessionDescriptionPayload)
    case iceCandidate(IceCandidatePayload)
    case peerLeft(PeerLeftPayload)
    case pong(String)
    case error(ErrorPayload)
    case unknown(String)
}
