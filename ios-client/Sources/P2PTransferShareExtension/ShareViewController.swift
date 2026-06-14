import UIKit
import UniformTypeIdentifiers

final class ShareViewController: UIViewController {
    private let sharedImportStore = SharedImportStore()
    private let statusLabel = UILabel()
    private let actionButton = UIButton(type: .system)
    private var hasProcessedItems = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        configureLayout()
        updateStatus("正在准备导入系统分享的文件…", actionTitle: "完成", enabled: false)
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        guard !hasProcessedItems else {
            return
        }
        hasProcessedItems = true
        Task { @MainActor in
            await processIncomingItems()
        }
    }

    private func configureLayout() {
        statusLabel.translatesAutoresizingMaskIntoConstraints = false
        statusLabel.numberOfLines = 0
        statusLabel.font = .preferredFont(forTextStyle: .body)
        statusLabel.textAlignment = .center

        actionButton.translatesAutoresizingMaskIntoConstraints = false
        actionButton.addTarget(self, action: #selector(finishSharing), for: .touchUpInside)

        let stack = UIStackView(arrangedSubviews: [statusLabel, actionButton])
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        stack.alignment = .fill

        view.addSubview(stack)
        NSLayoutConstraint.activate([
            stack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
            stack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
            stack.centerYAnchor.constraint(equalTo: view.centerYAnchor)
        ])
    }

    @MainActor
    private func processIncomingItems() async {
        guard sharedImportStore.isAvailable() else {
            updateStatus("当前分享扩展无法访问共享容器。请先确认主 App 与扩展都启用了同一个 App Group。", actionTitle: "关闭", enabled: true)
            return
        }

        let payloads = await loadPayloads()
        guard !payloads.isEmpty else {
            updateStatus("没有找到可导入的文件。请从“文件”或“照片”里重新选择要分享到 轻传 NAS 的内容。", actionTitle: "关闭", enabled: true)
            return
        }

        let saved = sharedImportStore.saveImports(payloads)
        if saved.isEmpty {
            updateStatus("分享文件写入失败。请稍后重试。", actionTitle: "关闭", enabled: true)
            return
        }

        updateStatus("已导入 \(saved.count) 项文件。返回 轻传 NAS App 后，这些文件会出现在“系统分享导入”区域，可继续加入发送队列。", actionTitle: "完成", enabled: true)
    }

    private func loadPayloads() async -> [SharedImportPayload] {
        let items = extensionContext?.inputItems.compactMap { $0 as? NSExtensionItem } ?? []
        var payloads: [SharedImportPayload] = []

        for item in items {
            for provider in item.attachments ?? [] {
                if let payload = await loadPayload(from: provider) {
                    payloads.append(payload)
                }
            }
        }

        return payloads
    }

    private func loadPayload(from provider: NSItemProvider) async -> SharedImportPayload? {
        let candidateTypes: [UTType] = [.fileURL, .image, .data, .item]

        for type in candidateTypes where provider.hasItemConformingToTypeIdentifier(type.identifier) {
            if let payload = await loadPayload(from: provider, type: type) {
                return payload
            }
        }

        return nil
    }

    private func loadPayload(from provider: NSItemProvider, type: UTType) async -> SharedImportPayload? {
        if let fileURL = await loadFileURL(from: provider, type: type) {
            let didStart = fileURL.startAccessingSecurityScopedResource()
            defer {
                if didStart {
                    fileURL.stopAccessingSecurityScopedResource()
                }
            }

            guard let data = try? Data(contentsOf: fileURL) else {
                return nil
            }

            let name = provider.suggestedName?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false
                ? provider.suggestedName!
                : fileURL.lastPathComponent

            return SharedImportPayload(
                name: name,
                relativePath: name,
                mimeType: UTType(filenameExtension: fileURL.pathExtension)?.preferredMIMEType ?? type.preferredMIMEType ?? "application/octet-stream",
                data: data
            )
        }

        if let data = await loadData(from: provider, type: type) {
            let defaultName = provider.suggestedName?.isEmpty == false ? provider.suggestedName! : "shared-file"
            return SharedImportPayload(
                name: defaultName,
                relativePath: defaultName,
                mimeType: type.preferredMIMEType ?? "application/octet-stream",
                data: data
            )
        }

        return nil
    }

    private func loadFileURL(from provider: NSItemProvider, type: UTType) async -> URL? {
        await withCheckedContinuation { continuation in
            provider.loadFileRepresentation(forTypeIdentifier: type.identifier) { url, _ in
                guard let url else {
                    continuation.resume(returning: nil)
                    return
                }

                let targetURL = FileManager.default.temporaryDirectory.appendingPathComponent("\(UUID().uuidString)-\(url.lastPathComponent)")
                try? FileManager.default.removeItem(at: targetURL)
                do {
                    try FileManager.default.copyItem(at: url, to: targetURL)
                    continuation.resume(returning: targetURL)
                } catch {
                    continuation.resume(returning: nil)
                }
            }
        }
    }

    private func loadData(from provider: NSItemProvider, type: UTType) async -> Data? {
        await withCheckedContinuation { continuation in
            provider.loadDataRepresentation(forTypeIdentifier: type.identifier) { data, _ in
                continuation.resume(returning: data)
            }
        }
    }

    private func updateStatus(_ message: String, actionTitle: String, enabled: Bool) {
        statusLabel.text = message
        actionButton.setTitle(actionTitle, for: .normal)
        actionButton.isEnabled = enabled
    }

    @objc
    private func finishSharing() {
        extensionContext?.completeRequest(returningItems: nil)
    }
}
