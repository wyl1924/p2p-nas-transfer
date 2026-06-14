import Foundation

enum P2PProtocol {
    static let discoveryMulticastAddress = "239.255.42.99"
    static let discoveryPort = 41235
    static let discoveryAnnounceIntervalMs: UInt64 = 1_500
    static let discoveryPeerTTLms: UInt64 = 5_000
    static let lanSignalTimeoutMs: UInt64 = 30_000
    static let lanPairingSessionTTLms: UInt64 = 2 * 60 * 1_000
    static let defaultTransferChunkSize = 64 * 1024
    static let roomInviteURIPrefix = "p2p://join"
    static let defaultStunURLs = ["stun:stun.l.google.com:19302"]
}

enum MessageType: String, Codable {
    case createRoom = "create_room"
    case roomCreated = "room_created"
    case joinRoom = "join_room"
    case roomJoined = "room_joined"
    case peerJoined = "peer_joined"
    case offer = "offer"
    case answer = "answer"
    case iceCandidate = "ice_candidate"
    case peerLeft = "peer_left"
    case error = "error"
    case ping = "ping"
    case pong = "pong"
}

enum RemoteConnectionType: String, Codable {
    case lan
    case p2p
    case failed
}

enum TransferControlKind: String, Codable {
    case hello = "hello"
    case fileManifest = "file_manifest"
    case fileResumeRequest = "file_resume_request"
    case fileResumeAck = "file_resume_ack"
    case fileComplete = "file_complete"
    case fileError = "file_error"
    case fileListRequest = "file_list_request"
    case fileListResponse = "file_list_response"
    case filePullRequest = "file_pull_request"
    case filePullResponse = "file_pull_response"
}
