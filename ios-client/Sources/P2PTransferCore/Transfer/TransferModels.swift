import Foundation

struct OutgoingTransferDescriptor: Equatable {
    let id: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let chunkSize: Int
    let totalChunks: Int
    let sha256: String
    let data: Data
    let bookmarkData: Data?
}

struct OutgoingQueueItemSnapshot: Equatable, Identifiable {
    let id: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
}

struct RemoteDirectoryEntrySnapshot: Equatable, Identifiable {
    let id: String
    let name: String
    let relativePath: String
    let entryType: String
    let size: Int64
    let mimeType: String
    let modifiedAt: Int64
}

struct TransferProgressSnapshot: Equatable {
    let transferID: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let direction: String
    let status: String
    let transferredBytes: Int64
    let currentChunk: Int
    let totalChunks: Int
    let sha256: String
    let statusDetail: String
    let speedBytesPerSecond: Double
    let remainingSeconds: Double?
    let resumeFromChunk: Int
    let resumedBytes: Int64
    let startedAtMs: Int64
    let completedAtMs: Int64
    let error: String
    let verified: Bool
}

struct IncomingTransferState: Equatable {
    let id: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let chunkSize: Int
    let totalChunks: Int
    let sha256: String
    var receivedBytes: Int64 = 0
    var receivedChunks: [Data] = []
    var verified: Bool = false
    var status: String = "receiving"
}

struct TransferHistoryEntry: Codable, Equatable {
    let id: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let direction: String
    let verified: Bool
    let sha256: String
    let savedPath: String
    let cachedLocally: Bool
    let completedAtMs: Int64
    let completedAt: String
}

struct ReceivedChunksSummary: Equatable {
    let resumeFromChunk: Int
    let receivedBytes: Int64
}

struct TransferManifest: Equatable {
    let transferID: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let chunkSize: Int
    let totalChunks: Int
    let sha256: String
}

struct ReceivedFileSummary: Codable, Equatable {
    let transferID: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let sha256: String
    let cachedPath: String
    let completedAtMs: Int64
}

struct ReceivedFileArtifact: Equatable {
    let summary: ReceivedFileSummary
    let data: Data
}
