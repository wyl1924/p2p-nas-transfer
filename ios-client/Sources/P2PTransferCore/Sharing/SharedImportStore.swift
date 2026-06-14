import Foundation

struct SharedImportItem: Codable, Equatable, Identifiable {
    let id: String
    let name: String
    let relativePath: String
    let mimeType: String
    let filePath: String
    let createdAtMs: Int64

    var fileURL: URL {
        URL(fileURLWithPath: filePath)
    }
}

struct SharedImportPayload: Equatable {
    let name: String
    let relativePath: String
    let mimeType: String
    let data: Data
}

final class SharedImportStore {
    static let appGroupIdentifier = "group.com.p2p.transfer"

    private let fileManager: FileManager
    private let containerURL: URL?
    private let filesDirectoryURL: URL?
    private let indexURL: URL?
    private let encoder = JSONEncoder()
    private let decoder = JSONDecoder()

    init(fileManager: FileManager = .default) {
        self.fileManager = fileManager
        self.containerURL = fileManager.containerURL(forSecurityApplicationGroupIdentifier: Self.appGroupIdentifier)
        self.filesDirectoryURL = containerURL?.appendingPathComponent("shared-imports", isDirectory: true)
        self.indexURL = containerURL?.appendingPathComponent("shared-imports.json")
        if let filesDirectoryURL {
            try? fileManager.createDirectory(at: filesDirectoryURL, withIntermediateDirectories: true)
        }
    }

    func isAvailable() -> Bool {
        containerURL != nil && filesDirectoryURL != nil && indexURL != nil
    }

    @discardableResult
    func saveImports(_ payloads: [SharedImportPayload]) -> [SharedImportItem] {
        guard let filesDirectoryURL else {
            return []
        }

        var existingItems = loadPendingItems()
        let newItems = payloads.compactMap { payload -> SharedImportItem? in
            let normalizedName = payload.name.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !normalizedName.isEmpty else {
                return nil
            }

            let itemID = UUID().uuidString
            let safeName = normalizedName.replacingOccurrences(of: #"[^A-Za-z0-9._-]"#, with: "_", options: .regularExpression)
            let targetURL = filesDirectoryURL.appendingPathComponent("\(itemID)-\(safeName)")
            do {
                try payload.data.write(to: targetURL, options: [.atomic])
                return SharedImportItem(
                    id: itemID,
                    name: normalizedName,
                    relativePath: payload.relativePath.isEmpty ? normalizedName : payload.relativePath,
                    mimeType: payload.mimeType.isEmpty ? "application/octet-stream" : payload.mimeType,
                    filePath: targetURL.path,
                    createdAtMs: ProtocolFormats.nowMs()
                )
            } catch {
                return nil
            }
        }

        existingItems.insert(contentsOf: newItems, at: 0)
        persistPendingItems(existingItems)
        return newItems
    }

    func loadPendingItems() -> [SharedImportItem] {
        guard let indexURL, let data = try? Data(contentsOf: indexURL) else {
            return []
        }
        let items = (try? decoder.decode([SharedImportItem].self, from: data)) ?? []
        let validItems = items.filter { fileManager.fileExists(atPath: $0.filePath) }
        if validItems.count != items.count {
            persistPendingItems(validItems)
        }
        return validItems
    }

    func removePendingItems(ids: [String]) {
        guard !ids.isEmpty else {
            return
        }
        let removing = Set(ids)
        let remaining = loadPendingItems().filter { item in
            if removing.contains(item.id) {
                removeFileIfNeeded(at: item.fileURL)
                return false
            }
            return true
        }
        persistPendingItems(remaining)
    }

    func clearAll() {
        loadPendingItems().forEach { item in
            removeFileIfNeeded(at: item.fileURL)
        }
        persistPendingItems([])
    }

    private func persistPendingItems(_ items: [SharedImportItem]) {
        guard let indexURL else {
            return
        }
        if items.isEmpty {
            removeFileIfNeeded(at: indexURL)
            return
        }
        if let data = try? encoder.encode(items) {
            try? data.write(to: indexURL, options: [.atomic])
        }
    }

    private func removeFileIfNeeded(at url: URL) {
        guard fileManager.fileExists(atPath: url.path) else {
            return
        }
        try? fileManager.removeItem(at: url)
    }
}
