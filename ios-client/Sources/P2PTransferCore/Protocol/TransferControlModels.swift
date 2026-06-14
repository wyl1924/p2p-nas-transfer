import Foundation

struct SecureHelloPayload: Codable, Equatable {
    let algorithm: String
    let publicKey: String
}

struct HelloPayload: Codable, Equatable {
    let kind: TransferControlKind
    let deviceName: String
    let sentAt: Int64
    let crypto: SecureHelloPayload

    init(kind: TransferControlKind = .hello, deviceName: String, sentAt: Int64, crypto: SecureHelloPayload) {
        self.kind = kind
        self.deviceName = deviceName
        self.sentAt = sentAt
        self.crypto = crypto
    }
}

struct FileManifestPayload: Codable, Equatable {
    let kind: TransferControlKind
    let transferID: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let chunkSize: Int
    let totalChunks: Int
    let sha256: String

    enum CodingKeys: String, CodingKey {
        case kind
        case transferID = "transferId"
        case name
        case relativePath
        case size
        case mimeType
        case chunkSize
        case totalChunks
        case sha256
    }
}

struct FileResumeRequestPayload: Codable, Equatable {
    let kind: TransferControlKind
    let transferID: String
    let name: String
    let relativePath: String
    let size: Int64
    let sha256: String
    let resumeFromChunk: Int
    let receivedBytes: Int64

    enum CodingKeys: String, CodingKey {
        case kind
        case transferID = "transferId"
        case name
        case relativePath
        case size
        case sha256
        case resumeFromChunk
        case receivedBytes
    }
}

typealias FileResumeAckPayload = FileResumeRequestPayload

struct FileCompletePayload: Codable, Equatable {
    let kind: TransferControlKind
    let transferID: String
    let size: Int64
    let sha256: String

    enum CodingKeys: String, CodingKey {
        case kind
        case transferID = "transferId"
        case size
        case sha256
    }
}

struct FileErrorPayload: Codable, Equatable {
    let kind: TransferControlKind
    let message: String

    init(kind: TransferControlKind = .fileError, message: String) {
        self.kind = kind
        self.message = message
    }
}

enum TransferControlMessage: Equatable {
    case hello(HelloPayload)
    case fileManifest(FileManifestPayload)
    case fileResumeRequest(FileResumeRequestPayload)
    case fileResumeAck(FileResumeAckPayload)
    case fileComplete(FileCompletePayload)
    case fileError(FileErrorPayload)
    case unknown(String)
}
