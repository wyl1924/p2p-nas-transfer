import CryptoKit
import Foundation

enum TransferUtils {
    static func createOutgoingTransfer(
        name: String,
        data: Data,
        relativePath: String? = nil,
        mimeType: String = "application/octet-stream",
        size: Int64? = nil,
        bookmarkData: Data? = nil
    ) -> OutgoingTransferDescriptor {
        let normalizedName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedRelativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: normalizedName)
        let normalizedSize = size ?? Int64(data.count)
        let totalChunks = Int(ceil(Double(normalizedSize) / Double(P2PProtocol.defaultTransferChunkSize)))
        return OutgoingTransferDescriptor(
            id: UUID().uuidString,
            name: normalizedName,
            relativePath: normalizedRelativePath,
            size: normalizedSize,
            mimeType: mimeType.isEmpty ? "application/octet-stream" : mimeType,
            chunkSize: P2PProtocol.defaultTransferChunkSize,
            totalChunks: max(totalChunks, 1),
            sha256: digest(data: data),
            data: data,
            bookmarkData: bookmarkData
        )
    }

    static func digest(data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    static func formatBytes(_ bytes: Int64) -> String {
        guard bytes > 0 else { return "0 B" }
        let units = ["B", "KB", "MB", "GB", "TB"]
        var value = Double(bytes)
        var unitIndex = 0
        while value >= 1024, unitIndex < units.count - 1 {
            value /= 1024
            unitIndex += 1
        }
        let digits: Int
        if unitIndex == 0 {
            digits = 0
        } else if value >= 100 {
            digits = 0
        } else if value >= 10 {
            digits = 1
        } else {
            digits = 2
        }
        return String(format: "%.\(digits)f %@", value, units[unitIndex])
    }

    static func formatSpeed(_ bytesPerSecond: Double) -> String {
        guard bytesPerSecond.isFinite, bytesPerSecond > 0 else { return "0 B/s" }
        return "\(formatBytes(Int64(bytesPerSecond)))/s"
    }

    static func estimateRemainingSeconds(bytesTransferred: Int64, totalBytes: Int64, bytesPerSecond: Double) -> Double? {
        guard bytesPerSecond.isFinite, bytesPerSecond > 0 else { return nil }
        let remaining = max(0, totalBytes - bytesTransferred)
        return Double(remaining) / bytesPerSecond
    }

    static func formatDuration(_ seconds: Double?) -> String {
        guard let seconds, seconds.isFinite, seconds >= 0 else { return "--" }
        let rounded = Int64(ceil(seconds))
        let hours = rounded / 3600
        let minutes = (rounded % 3600) / 60
        let secs = rounded % 60
        if hours > 0 { return "\(hours)h \(minutes)m" }
        if minutes > 0 { return "\(minutes)m \(secs)s" }
        return "\(secs)s"
    }

    static func buildTransferFingerprint(sha256: String?, size: Int64, relativePath: String?, name: String?) -> String {
        let normalizedPath = ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: name ?? "")
        let escapedHash = (sha256 ?? "").replacingOccurrences(of: "\"", with: "\\\"")
        let escapedPath = normalizedPath.replacingOccurrences(of: "\"", with: "\\\"")
        return "[\"\(escapedHash)\",\(size),\"\(escapedPath)\"]"
    }

    static func canResumeIncomingTransfer(_ existingTransfer: IncomingTransferState?, manifest: TransferManifest?) -> Bool {
        guard let existingTransfer, let manifest else { return false }
        guard !existingTransfer.receivedChunks.isEmpty else { return false }
        return existingTransfer.name == manifest.name &&
            ProtocolFormats.normalizeTransferRelativePath(existingTransfer.relativePath, fallbackName: existingTransfer.name) ==
            ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, fallbackName: manifest.name) &&
            existingTransfer.size == manifest.size &&
            existingTransfer.sha256 == manifest.sha256 &&
            existingTransfer.receivedBytes > 0 &&
            existingTransfer.receivedBytes < existingTransfer.size
    }

    static func summarizeReceivedChunks(_ receivedChunks: [Data], totalSize: Int64 = 0) -> ReceivedChunksSummary {
        let receivedBytes = receivedChunks.reduce(0) { $0 + Int64($1.count) }
        return ReceivedChunksSummary(
            resumeFromChunk: receivedChunks.count,
            receivedBytes: totalSize > 0 ? min(receivedBytes, totalSize) : receivedBytes
        )
    }

    static func createIncomingTransfer(_ manifest: TransferManifest) -> IncomingTransferState {
        IncomingTransferState(
            id: manifest.transferID,
            name: manifest.name,
            relativePath: ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, fallbackName: manifest.name),
            size: manifest.size,
            mimeType: manifest.mimeType,
            chunkSize: manifest.chunkSize,
            totalChunks: manifest.totalChunks,
            sha256: manifest.sha256
        )
    }

    static func createTransferHistoryEntry(
        id: String,
        name: String,
        relativePath: String,
        size: Int64,
        mimeType: String,
        direction: String,
        verified: Bool,
        sha256: String,
        completedAtMs: Int64 = ProtocolFormats.nowMs(),
        savedPath: String = "",
        cachedLocally: Bool = false
    ) -> TransferHistoryEntry {
        TransferHistoryEntry(
            id: id,
            name: name,
            relativePath: ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: name),
            size: size,
            mimeType: mimeType.isEmpty ? "application/octet-stream" : mimeType,
            direction: direction,
            verified: verified,
            sha256: sha256,
            savedPath: savedPath,
            cachedLocally: cachedLocally,
            completedAtMs: completedAtMs,
            completedAt: ISO8601DateFormatter().string(from: Date(timeIntervalSince1970: TimeInterval(completedAtMs) / 1000))
        )
    }

    static func mergeChunks(_ chunks: [Data], expectedSize: Int64 = 0) -> Data {
        var result = Data()
        if expectedSize > 0 {
            result.reserveCapacity(Int(expectedSize))
        }
        chunks.forEach { result.append($0) }
        return result
    }
}
