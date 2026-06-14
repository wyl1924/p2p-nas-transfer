import Foundation

private let maxPersistedHistoryEntries = 20

private struct PersistedOutgoingQueueEntry: Codable {
    let id: String
    let name: String
    let relativePath: String
    let mimeType: String
    let bookmarkData: Data
    let updatedAt: Int64
}

private struct PersistedIncomingTransferEntry: Codable {
    let id: String
    let name: String
    let relativePath: String
    let size: Int64
    let mimeType: String
    let chunkSize: Int
    let totalChunks: Int
    let sha256: String
    let receivedBytes: Int64
    let receivedChunkCount: Int
    let partialPath: String
}

final class TransferRuntimeStore {
    private let fileManager: FileManager
    private let runtimeDirectoryURL: URL
    private let outgoingQueueURL: URL
    private let historyURL: URL
    private let latestReceivedURL: URL
    private let incomingTransferURL: URL
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    init(fileManager: FileManager = .default) {
        self.fileManager = fileManager
        let baseDirectory = fileManager.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? fileManager.temporaryDirectory
        self.runtimeDirectoryURL = baseDirectory.appendingPathComponent("p2p-runtime", isDirectory: true)
        self.outgoingQueueURL = runtimeDirectoryURL.appendingPathComponent("outgoing-queue.json")
        self.historyURL = runtimeDirectoryURL.appendingPathComponent("transfer-history.json")
        self.latestReceivedURL = runtimeDirectoryURL.appendingPathComponent("latest-received.json")
        self.incomingTransferURL = runtimeDirectoryURL.appendingPathComponent("incoming-transfer.json")
        try? fileManager.createDirectory(at: runtimeDirectoryURL, withIntermediateDirectories: true)
    }

    func persistOutgoingQueue(_ descriptors: [OutgoingTransferDescriptor]) {
        let entries = descriptors.compactMap { descriptor -> PersistedOutgoingQueueEntry? in
            guard let bookmarkData = descriptor.bookmarkData, !bookmarkData.isEmpty else {
                return nil
            }
            return PersistedOutgoingQueueEntry(
                id: descriptor.id,
                name: descriptor.name,
                relativePath: descriptor.relativePath,
                mimeType: descriptor.mimeType,
                bookmarkData: bookmarkData,
                updatedAt: ProtocolFormats.nowMs()
            )
        }
        write(entries, to: outgoingQueueURL)
    }

    func loadOutgoingQueue() -> [OutgoingTransferDescriptor] {
        let entries: [PersistedOutgoingQueueEntry] = readArray(from: outgoingQueueURL)
        return entries.compactMap { entry in
            guard let restored = restoreDescriptor(from: entry) else {
                return nil
            }
            return restored
        }
    }

    func persistTransferHistory(_ entries: [TransferHistoryEntry]) {
        write(Array(entries.prefix(maxPersistedHistoryEntries)), to: historyURL)
    }

    func loadTransferHistory() -> [TransferHistoryEntry] {
        Array(readArray(from: historyURL).prefix(maxPersistedHistoryEntries))
    }

    func persistLatestReceivedFile(_ summary: ReceivedFileSummary?) {
        guard let summary else {
            removeFileIfNeeded(at: latestReceivedURL)
            return
        }
        write(summary, to: latestReceivedURL)
    }

    func loadLatestReceivedFile() -> ReceivedFileSummary? {
        guard let summary: ReceivedFileSummary = readValue(from: latestReceivedURL) else {
            return nil
        }
        guard !summary.cachedPath.isEmpty, fileManager.fileExists(atPath: summary.cachedPath) else {
            removeFileIfNeeded(at: latestReceivedURL)
            return nil
        }
        return summary
    }

    func persistIncomingTransferSnapshot(_ state: IncomingTransferState) {
        let partialURL = incomingPartialURL(transferID: state.id)
        let mergedData = TransferUtils.mergeChunks(state.receivedChunks, expectedSize: state.receivedBytes)
        try? mergedData.write(to: partialURL, options: [.atomic])
        let entry = PersistedIncomingTransferEntry(
            id: state.id,
            name: state.name,
            relativePath: state.relativePath,
            size: state.size,
            mimeType: state.mimeType,
            chunkSize: state.chunkSize,
            totalChunks: state.totalChunks,
            sha256: state.sha256,
            receivedBytes: state.receivedBytes,
            receivedChunkCount: state.receivedChunks.count,
            partialPath: partialURL.path
        )
        write(entry, to: incomingTransferURL)
    }

    func appendIncomingChunk(state: IncomingTransferState, chunk: Data) {
        guard var entry: PersistedIncomingTransferEntry = readValue(from: incomingTransferURL), entry.id == state.id else {
            persistIncomingTransferSnapshot(state)
            return
        }

        let partialURL = URL(fileURLWithPath: entry.partialPath)
        if !fileManager.fileExists(atPath: partialURL.path) {
            persistIncomingTransferSnapshot(state)
            return
        }

        if let fileHandle = try? FileHandle(forWritingTo: partialURL) {
            defer { try? fileHandle.close() }
            _ = try? fileHandle.seekToEnd()
            try? fileHandle.write(contentsOf: chunk)
        } else {
            persistIncomingTransferSnapshot(state)
            return
        }

        entry = PersistedIncomingTransferEntry(
            id: entry.id,
            name: entry.name,
            relativePath: entry.relativePath,
            size: entry.size,
            mimeType: entry.mimeType,
            chunkSize: entry.chunkSize,
            totalChunks: entry.totalChunks,
            sha256: entry.sha256,
            receivedBytes: state.receivedBytes,
            receivedChunkCount: state.receivedChunks.count,
            partialPath: partialURL.path
        )
        write(entry, to: incomingTransferURL)
    }

    func loadIncomingTransfer(manifest: TransferManifest) -> IncomingTransferState? {
        guard let entry: PersistedIncomingTransferEntry = readValue(from: incomingTransferURL) else {
            return nil
        }

        let normalizedManifestPath = ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, fallbackName: manifest.name)
        guard entry.id == manifest.transferID,
              entry.name == manifest.name,
              entry.relativePath == normalizedManifestPath,
              entry.size == manifest.size,
              entry.sha256 == manifest.sha256,
              entry.chunkSize == manifest.chunkSize,
              entry.totalChunks == manifest.totalChunks
        else {
            return nil
        }

        let partialURL = URL(fileURLWithPath: entry.partialPath)
        guard let data = try? Data(contentsOf: partialURL), !data.isEmpty, Int64(data.count) < manifest.size else {
            clearIncomingTransfer()
            return nil
        }

        let chunks = splitIncomingChunks(data, chunkSize: manifest.chunkSize)
        guard !chunks.isEmpty else {
            clearIncomingTransfer()
            return nil
        }

        var state = TransferUtils.createIncomingTransfer(manifest)
        state.receivedBytes = min(Int64(data.count), manifest.size)
        state.receivedChunks = chunks
        state.status = "negotiating"
        return state
    }

    func clearIncomingTransfer() {
        if let entry: PersistedIncomingTransferEntry = readValue(from: incomingTransferURL) {
            removeFileIfNeeded(at: URL(fileURLWithPath: entry.partialPath))
        }
        removeFileIfNeeded(at: incomingTransferURL)
    }

    private func restoreDescriptor(from entry: PersistedOutgoingQueueEntry) -> OutgoingTransferDescriptor? {
        var isStale = false
        guard let url = try? URL(
            resolvingBookmarkData: entry.bookmarkData,
            options: [],
            relativeTo: nil,
            bookmarkDataIsStale: &isStale
        ) else {
            return nil
        }

        let didStart = url.startAccessingSecurityScopedResource()
        defer {
            if didStart {
                url.stopAccessingSecurityScopedResource()
            }
        }

        guard let data = try? Data(contentsOf: url) else {
            return nil
        }

        let descriptor = TransferUtils.createOutgoingTransfer(
            name: entry.name,
            data: data,
            relativePath: entry.relativePath,
            mimeType: entry.mimeType,
            bookmarkData: entry.bookmarkData
        )
        return OutgoingTransferDescriptor(
            id: entry.id.isEmpty ? descriptor.id : entry.id,
            name: descriptor.name,
            relativePath: descriptor.relativePath,
            size: descriptor.size,
            mimeType: descriptor.mimeType,
            chunkSize: descriptor.chunkSize,
            totalChunks: descriptor.totalChunks,
            sha256: descriptor.sha256,
            data: descriptor.data,
            bookmarkData: descriptor.bookmarkData
        )
    }

    private func write<T: Encodable>(_ value: T, to url: URL) {
        if let data = try? encoder.encode(value) {
            try? data.write(to: url, options: [.atomic])
        }
    }

    private func readValue<T: Decodable>(from url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else {
            return nil
        }
        return try? decoder.decode(T.self, from: data)
    }

    private func readArray<T: Decodable>(from url: URL) -> [T] {
        readValue(from: url) ?? []
    }

    private func removeFileIfNeeded(at url: URL) {
        guard fileManager.fileExists(atPath: url.path) else {
            return
        }
        try? fileManager.removeItem(at: url)
    }

    private func incomingPartialURL(transferID: String) -> URL {
        runtimeDirectoryURL.appendingPathComponent("\(transferID).partial")
    }

    private func splitIncomingChunks(_ data: Data, chunkSize: Int) -> [Data] {
        guard !data.isEmpty, chunkSize > 0 else {
            return []
        }

        var chunks: [Data] = []
        var offset = 0
        while offset < data.count {
            let end = min(offset + chunkSize, data.count)
            chunks.append(data.subdata(in: offset..<end))
            offset = end
        }
        return chunks
    }
}
