import CoreImage.CIFilterBuiltins
import PhotosUI
import SwiftUI
import UIKit
import UniformTypeIdentifiers
import Vision
import VisionKit

struct ContentView: View {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var roomController = RoomController(deviceName: UIDevice.current.name)
    private let sharedImportStore = SharedImportStore()
    @State private var signalURL = "ws://127.0.0.1:8080/ws"
    @State private var roomCode = ""
    @State private var invitePayload = ""
    @State private var pairingStatus = "二维码配对、房间协商和单文件收发主链路已接入。"
    @State private var signalProbeSummary = "还没有执行信令自检。"
    @State private var signalProbeDetails = "这里会展示 /health、/version 和 /ice-config 的检查结果。"
    @State private var exportedDocument = ExportedFileDocument(data: Data(), fileName: "received-file.bin")
    @State private var showFileImporter = false
    @State private var showFileExporter = false
    @State private var showInviteScanner = false
    @State private var selectedQRCodePhoto: PhotosPickerItem?
    @State private var pendingSharedImports: [SharedImportItem] = []

    var body: some View {
        NavigationStack {
            Form {
                Section("配对与房间") {
                    TextField("ws://example.com/ws", text: $signalURL)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()

                    TextField("输入 6 位房间号", text: $roomCode)
                        .keyboardType(.numberPad)

                    TextField("粘贴 p2p://join?... 邀请串", text: $invitePayload, axis: .vertical)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()

                    HStack {
                        Button("创建房间") {
                            Task { await roomController.createRoom(signalURL: signalURL, deviceName: UIDevice.current.name) }
                        }
                        Button("加入房间") {
                            Task { await roomController.joinRoom(rawInput: invitePayload.isEmpty ? roomCode : invitePayload, currentSignalURL: signalURL, deviceName: UIDevice.current.name) }
                        }
                    }

                    HStack {
                        Button("检查信令") { Task { await checkSignal() } }
                        Button("心跳") { roomController.sendPing() }
                        Button("断开") { roomController.disconnect() }
                    }

                    HStack {
                        Button("相机扫码") {
                            showInviteScanner = true
                        }
                        .disabled(!InviteQRCodeScannerView.isSupported)

                        PhotosPicker(selection: $selectedQRCodePhoto, matching: .images) {
                            Text("识别二维码图片")
                        }
                    }

                    Text(pairingStatus).font(.footnote)
                    Text(signalProbeSummary).font(.footnote)
                    Text(signalProbeDetails).font(.caption).foregroundStyle(.secondary)

                    if let qrImage = makeInviteQRCode() {
                        Image(uiImage: qrImage)
                            .interpolation(.none)
                            .resizable()
                            .scaledToFit()
                            .frame(maxWidth: 220, maxHeight: 220)
                    }
                }

                Section("运行状态") {
                    Text(roomController.snapshot.feedbackTitle).font(.headline)
                    Text(roomController.snapshot.feedbackMessage).font(.subheadline)
                    Text(runtimeDetails).font(.caption).foregroundStyle(.secondary)
                }

                Section("同 WiFi 直连") {
                    HStack {
                        Button("开启接收") {
                            Task { await roomController.startLanReceiver() }
                        }
                        .disabled(roomController.snapshot.lanReceiverState.active)

                        Button("停止接收") {
                            roomController.stopLanReceiver()
                        }
                        .disabled(!roomController.snapshot.lanReceiverState.active)
                    }

                    Button("刷新附近设备") {
                        roomController.refreshLanPeers()
                    }
                    .disabled(!roomController.snapshot.lanReceiverState.active)

                    Text(lanReceiverSummary).font(.footnote)
                    Text(lanPeersSummary).font(.footnote).foregroundStyle(.secondary)

                    ForEach(roomController.snapshot.nearbyPeers) { peer in
                        Button {
                            Task { await roomController.connectLanPeer(peer) }
                        } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(peer.deviceName)
                                Text("配对码 \(peer.pairingCode) · \(peer.address):\(peer.signalPort)")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                }

                Section("系统分享导入") {
                    HStack {
                        Button("刷新分享入口") {
                            reloadSharedImportItems()
                        }
                        Spacer()
                        Text("待导入 \(pendingSharedImports.count) 项")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    if pendingSharedImports.isEmpty {
                        Text("当前没有来自系统“分享到 轻传 NAS”的待发送文件。")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    } else {
                        Button("全部加入发送队列") {
                            importSharedItems(pendingSharedImports)
                        }
                        .disabled(!canSendFiles)

                        ForEach(pendingSharedImports) { item in
                            Button {
                                importSharedItems([item])
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(item.relativePath)
                                    Text("\(item.mimeType) · \(item.fileURL.lastPathComponent)")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .disabled(!canSendFiles)
                        }
                    }
                }

                Section("轻量 NAS") {
                    HStack {
                        Button("浏览远端共享") {
                            roomController.requestRemoteDirectory(roomController.snapshot.remoteDirectoryPath)
                        }
                        .disabled(!canSendFiles || roomController.snapshot.remoteDirectoryLoading)

                        Button("返回上级") {
                            openParentRemoteDirectory()
                        }
                        .disabled(
                            !canSendFiles ||
                            roomController.snapshot.remoteDirectoryLoading ||
                            ProtocolFormats.normalizeTransferRelativePath(roomController.snapshot.remoteDirectoryPath, fallbackName: "").isEmpty
                        )
                    }

                    Text(remoteShareSummary)
                        .font(.footnote)

                    if roomController.snapshot.remoteDirectoryEntries.isEmpty {
                        Text("当前目录没有条目，或远端还没有开放共享目录。")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                    } else {
                        ForEach(roomController.snapshot.remoteDirectoryEntries) { entry in
                            Button {
                                if entry.entryType == "directory" {
                                    roomController.requestRemoteDirectory(entry.relativePath)
                                } else {
                                    roomController.requestRemoteFile(entry.relativePath)
                                }
                            } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(entry.relativePath)
                                    Text(remoteEntryMeta(entry))
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .disabled(!canSendFiles)
                        }
                    }
                }

                Section("文件收发") {
                    HStack {
                        Button("选择文件发送") { showFileImporter = true }
                            .disabled(!canSendFiles)
                        Button("导出最近接收文件") { prepareExport() }
                            .disabled(!roomController.hasLatestReceivedFile())
                    }

                    Text(transferSummary(roomController.snapshot.outgoingTransfer, placeholder: "这里会展示当前发送任务的文件、分片、速度和剩余时间。"))
                        .font(.footnote)
                    Text(outgoingQueueSummary)
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                    Text(transferSummary(roomController.snapshot.incomingTransfer, placeholder: "这里会展示当前接收任务的文件、分片、速度和剩余时间。"))
                        .font(.footnote)
                    Text(latestReceivedSummary).font(.footnote)
                }

                Section("日志") {
                    ForEach(roomController.logs, id: \.self) { line in
                        Text(line).font(.caption.monospaced())
                    }
                }
            }
            .navigationTitle("轻传 NAS")
        }
        .fileImporter(isPresented: $showFileImporter, allowedContentTypes: [.data], allowsMultipleSelection: true) { result in
            guard case .success(let urls) = result else { return }
            importFiles(urls)
        }
        .fileExporter(isPresented: $showFileExporter, document: exportedDocument, contentType: .data, defaultFilename: exportedDocument.fileName) { _ in }
        .sheet(isPresented: $showInviteScanner) {
            InviteQRCodeScannerView(isPresented: $showInviteScanner) { payload in
                applyResolvedInvitePayload(payload, sourceLabel: "相机扫码")
            } onFailure: { message in
                pairingStatus = message
            }
        }
        .onAppear {
            refreshPairingStatus()
            reloadSharedImportItems()
        }
        .onChange(of: roomController.snapshot.activeRoomCode) { _, _ in
            syncInvitePayload()
        }
        .onChange(of: roomController.snapshot.activeRoomSignalURL) { _, _ in
            syncInvitePayload()
        }
        .onChange(of: signalURL) { _, _ in
            refreshPairingStatus()
        }
        .onChange(of: roomCode) { _, _ in
            refreshPairingStatus()
        }
        .onChange(of: invitePayload) { _, _ in
            refreshPairingStatus()
        }
        .onChange(of: selectedQRCodePhoto) { _, newValue in
            guard let newValue else { return }
            Task {
                await importQRCodePhoto(newValue)
            }
        }
        .onChange(of: scenePhase) { _, newValue in
            if newValue == .active {
                reloadSharedImportItems()
            }
        }
        .onOpenURL { url in
            handleIncomingURL(url)
        }
    }

    private var canSendFiles: Bool {
        roomController.snapshot.channelReady && roomController.snapshot.secureChannelReady
    }

    private var runtimeDetails: String {
        let expiresAt: String
        if roomController.snapshot.activeRoomExpiresAt > 0 {
            expiresAt = Date(timeIntervalSince1970: TimeInterval(roomController.snapshot.activeRoomExpiresAt) / 1000).formatted()
        } else {
            expiresAt = "--"
        }
        return """
        房间：\(roomController.snapshot.activeRoomCode.isEmpty ? "--" : roomController.snapshot.activeRoomCode)
        有效期：\(expiresAt)
        信令：\(roomController.snapshot.signalingConnected)
        连接：\(roomController.snapshot.connectionType) / \(roomController.snapshot.connectionState)
        ICE：\(roomController.snapshot.iceState)
        数据通道：\(roomController.snapshot.channelReady)
        端到端加密：\(roomController.snapshot.secureChannelReady)
        路径：\(roomController.snapshot.connectionDiagnostics.route)
        """
    }

    private var latestReceivedSummary: String {
        guard let latest = roomController.snapshot.latestReceivedFile else {
            return "最近还没有完成接收的文件。"
        }
        return """
        最近接收：\(latest.relativePath)
        大小：\(TransferUtils.formatBytes(latest.size))
        SHA-256：\(latest.sha256)
        缓存路径：\(latest.cachedPath)
        """
    }

    private var outgoingQueueSummary: String {
        if roomController.snapshot.outgoingQueue.isEmpty {
            return "当前没有排队中的发送文件。"
        }
        let items = roomController.snapshot.outgoingQueue
            .map { item in
                "• \(item.relativePath) (\(TransferUtils.formatBytes(item.size)))"
            }
            .joined(separator: "\n")
        return """
        待发送队列：\(roomController.snapshot.outgoingQueue.count) 项
        \(items)
        """
    }

    private var remoteShareSummary: String {
        if !canSendFiles {
            return "连接完成后可以请求远端共享目录列表。第一阶段主要面向“手机浏览电脑共享目录并主动拉取文件”。"
        }

        let shareName = roomController.snapshot.remoteDirectoryShareName.isEmpty ? "--" : roomController.snapshot.remoteDirectoryShareName
        let currentPath = ProtocolFormats.normalizeTransferRelativePath(roomController.snapshot.remoteDirectoryPath, fallbackName: "").isEmpty
            ? "/"
            : ProtocolFormats.normalizeTransferRelativePath(roomController.snapshot.remoteDirectoryPath, fallbackName: "")
        let stateText: String
        if roomController.snapshot.remoteDirectoryLoading {
            stateText = "正在请求远端目录列表..."
        } else if !roomController.snapshot.remoteDirectoryError.isEmpty {
            stateText = roomController.snapshot.remoteDirectoryError
        } else if !roomController.snapshot.remotePullStatus.isEmpty {
            stateText = roomController.snapshot.remotePullStatus
        } else if !roomController.snapshot.remoteDirectoryEntries.isEmpty {
            stateText = "已拿到 \(roomController.snapshot.remoteDirectoryEntries.count) 个条目"
        } else {
            stateText = "当前还没有请求远端目录列表。"
        }
        let lastUpdated: String
        if roomController.snapshot.remoteDirectoryLastUpdatedAt > 0 {
            lastUpdated = Date(timeIntervalSince1970: TimeInterval(roomController.snapshot.remoteDirectoryLastUpdatedAt) / 1000).formatted()
        } else {
            lastUpdated = "--"
        }

        return """
        远端共享：\(shareName)
        当前目录：\(currentPath)
        状态：\(stateText)
        最后刷新：\(lastUpdated)
        """
    }

    private var lanReceiverSummary: String {
        guard roomController.snapshot.lanReceiverState.active else {
            return "当前还没有开启局域网接收。开启后会广播本机配对码和本地握手端口。"
        }
        let expiresAt: String
        if roomController.snapshot.lanReceiverState.expiresAt > 0 {
            expiresAt = Date(timeIntervalSince1970: TimeInterval(roomController.snapshot.lanReceiverState.expiresAt) / 1000).formatted()
        } else {
            expiresAt = "--"
        }
        return """
        局域网接收：已开启
        监听端口：\(roomController.snapshot.lanReceiverState.signalPort.map(String.init) ?? "--")
        配对码：\(roomController.snapshot.lanReceiverState.pairingCode)
        有效期：\(expiresAt)
        """
    }

    private var lanPeersSummary: String {
        if roomController.snapshot.nearbyPeers.isEmpty {
            return "当前还没有发现附近设备。请确认两台设备在同一 WiFi，且对端已开启局域网接收。"
        }
        return """
        附近设备：\(roomController.snapshot.nearbyPeers.count) 台
        优先路径：同 WiFi 直连不走服务端信令
        """
    }

    private func checkSignal() async {
        do {
            let probe = try await SignalProbeService.probe(signalURL: signalURL)
            roomController.updateSignalProbe(probe)
            signalProbeSummary = probe.reachable ? "信令服务检查已完成，当前至少有一个关键端点可达。" : "信令服务检查失败，请检查地址、端口或网络。"
            signalProbeDetails = """
            /health：\(probe.endpoints.health)
            \(probe.health.ok ? probe.health.statusText : probe.health.error)

            /version：\(probe.endpoints.version)
            \(probe.version.ok ? probe.version.version : probe.version.error)

            /ice-config：\(probe.endpoints.iceConfig)
            \(probe.iceConfig.ok ? probe.iceConfig.stunURLs.joined(separator: ", ") : probe.iceConfig.error)
            """
            refreshPairingStatus()
        } catch {
            signalProbeSummary = error.localizedDescription
            signalProbeDetails = error.localizedDescription
        }
    }

    private func refreshPairingStatus() {
        let advice = PairingDraftAdvisor.analyze(
            PairingDraftInput(
                signalURL: signalURL,
                roomID: roomCode,
                invitePayload: invitePayload,
                signalProbe: roomController.snapshot.signalProbe
            )
        )
        pairingStatus = ([advice.title, advice.summary] + advice.nextActions).joined(separator: "\n")
    }

    private func applyResolvedInvitePayload(_ rawValue: String, sourceLabel: String) {
        do {
            let resolved = try PairingInviteResolver.resolve(rawValue: rawValue, currentSignalURL: signalURL)
            guard ProtocolFormats.isValidRoomCode(resolved.roomID) else {
                pairingStatus = "\(sourceLabel)：识别到的房间号无效"
                return
            }
            invitePayload = rawValue
            roomCode = resolved.roomID
            signalURL = resolved.signalURL
            refreshPairingStatus()
            pairingStatus = "\(sourceLabel)：已识别并回填房间号与信令地址，可直接加入房间。\n\(pairingStatus)"
        } catch {
            pairingStatus = "\(sourceLabel)：\(error.localizedDescription)"
        }
    }

    private func syncInvitePayload() {
        guard !roomController.snapshot.activeRoomCode.isEmpty, !roomController.snapshot.activeRoomSignalURL.isEmpty else { return }
        invitePayload = (try? ProtocolFormats.createRoomInvitePayload(roomID: roomController.snapshot.activeRoomCode, signalURL: roomController.snapshot.activeRoomSignalURL)) ?? invitePayload
        roomCode = roomController.snapshot.activeRoomCode
        signalURL = roomController.snapshot.activeRoomSignalURL
    }

    private func makeInviteQRCode() -> UIImage? {
        guard !invitePayload.isEmpty else { return nil }
        let context = CIContext()
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(invitePayload.utf8)
        guard let outputImage = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)),
              let cgImage = context.createCGImage(outputImage, from: outputImage.extent)
        else { return nil }
        return UIImage(cgImage: cgImage)
    }

    private func importFiles(_ urls: [URL]) {
        do {
            try urls.forEach { url in
                let didStartAccessing = url.startAccessingSecurityScopedResource()
                defer {
                    if didStartAccessing {
                        url.stopAccessingSecurityScopedResource()
                    }
                }
                let data = try Data(contentsOf: url)
                let bookmarkData = try? url.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil)
                roomController.sendFile(
                    name: url.lastPathComponent,
                    mimeType: UTType(filenameExtension: url.pathExtension)?.preferredMIMEType ?? "application/octet-stream",
                    data: data,
                    relativePath: url.lastPathComponent,
                    bookmarkData: bookmarkData
                )
            }
        } catch {
            pairingStatus = error.localizedDescription
        }
    }

    private func importSharedItems(_ items: [SharedImportItem]) {
        guard !items.isEmpty else {
            return
        }

        do {
            try items.forEach { item in
                let data = try Data(contentsOf: item.fileURL)
                let bookmarkData = try? item.fileURL.bookmarkData(options: [], includingResourceValuesForKeys: nil, relativeTo: nil)
                roomController.sendFile(
                    name: item.name,
                    mimeType: item.mimeType,
                    data: data,
                    relativePath: item.relativePath,
                    bookmarkData: bookmarkData
                )
            }
            sharedImportStore.removePendingItems(ids: items.map(\.id))
            reloadSharedImportItems()
            pairingStatus = "已把 \(items.count) 项来自系统分享入口的文件加入发送队列。"
        } catch {
            pairingStatus = "导入分享文件失败：\(error.localizedDescription)"
        }
    }

    private func reloadSharedImportItems() {
        pendingSharedImports = sharedImportStore.loadPendingItems()
    }

    @MainActor
    private func importQRCodePhoto(_ item: PhotosPickerItem) async {
        defer {
            selectedQRCodePhoto = nil
        }

        do {
            guard let data = try await item.loadTransferable(type: Data.self) else {
                pairingStatus = "无法读取所选二维码图片。"
                return
            }
            let payload = try decodeQRCodePayload(from: data)
            applyResolvedInvitePayload(payload, sourceLabel: "二维码图片识别")
        } catch {
            pairingStatus = "二维码图片识别失败：\(error.localizedDescription)"
        }
    }

    private func decodeQRCodePayload(from imageData: Data) throws -> String {
        let observations: [VNBarcodeObservation]
        if let image = UIImage(data: imageData), let cgImage = image.cgImage {
            let request = VNDetectBarcodesRequest()
            request.symbologies = [.QR]
            let handler = VNImageRequestHandler(cgImage: cgImage)
            try handler.perform([request])
            observations = (request.results as? [VNBarcodeObservation]) ?? []
        } else {
            throw CocoaError(.coderReadCorrupt)
        }

        if let payload = observations.compactMap(\.payloadStringValue).first(where: { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }) {
            return payload
        }

        throw CocoaError(.fileReadUnknown)
    }

    private func prepareExport() {
        guard let latest = roomController.snapshot.latestReceivedFile else { return }
        if let cachedData = try? Data(contentsOf: URL(fileURLWithPath: latest.cachedPath)) {
            exportedDocument = ExportedFileDocument(data: cachedData, fileName: latest.name)
            showFileExporter = true
        }
    }

    private func openParentRemoteDirectory() {
        let currentPath = ProtocolFormats.normalizeTransferRelativePath(roomController.snapshot.remoteDirectoryPath, fallbackName: "")
        guard !currentPath.isEmpty else { return }
        let parentPath = currentPath.split(separator: "/").dropLast().joined(separator: "/")
        roomController.requestRemoteDirectory(parentPath)
    }

    private func remoteEntryMeta(_ entry: RemoteDirectoryEntrySnapshot) -> String {
        if entry.entryType == "directory" {
            let modifiedAt = entry.modifiedAt > 0
                ? Date(timeIntervalSince1970: TimeInterval(entry.modifiedAt) / 1000).formatted()
                : "--"
            return "目录 · \(modifiedAt)"
        }
        return "文件 · \(TransferUtils.formatBytes(entry.size)) · \(entry.mimeType.isEmpty ? "application/octet-stream" : entry.mimeType)"
    }

    private func handleIncomingURL(_ url: URL) {
        guard url.scheme?.lowercased() == "p2p" else {
            return
        }
        applyResolvedInvitePayload(url.absoluteString, sourceLabel: "系统打开")
    }

    private func transferSummary(_ transfer: TransferProgressSnapshot?, placeholder: String) -> String {
        guard let transfer else { return placeholder }
        let progressText = "\(TransferUtils.formatBytes(transfer.transferredBytes)) / \(TransferUtils.formatBytes(transfer.size))"
        let chunkText = transfer.totalChunks > 0 ? "\(transfer.currentChunk) / \(transfer.totalChunks)" : "--"
        let speedText = TransferUtils.formatSpeed(transfer.speedBytesPerSecond)
        let etaText = TransferUtils.formatDuration(transfer.remainingSeconds)
        return """
        方向：\(transfer.direction)
        状态：\(transfer.status)
        文件：\(transfer.relativePath)
        进度：\(progressText)
        分片：\(chunkText)
        速度：\(speedText)
        剩余：\(etaText)
        说明：\(transfer.statusDetail)
        错误：\(transfer.error.isEmpty ? "--" : transfer.error)
        """
    }
}

private struct ExportedFileDocument: FileDocument {
    static var readableContentTypes: [UTType] { [.data] }
    var data: Data
    var fileName: String

    init(data: Data = Data(), fileName: String = "received-file.bin") {
        self.data = data
        self.fileName = fileName
    }

    init(configuration: ReadConfiguration) throws {
        self.data = configuration.file.regularFileContents ?? Data()
        self.fileName = "received-file.bin"
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        FileWrapper(regularFileWithContents: data)
    }
}

private struct InviteQRCodeScannerView: UIViewControllerRepresentable {
    static var isSupported: Bool {
        DataScannerViewController.isSupported && DataScannerViewController.isAvailable
    }

    @Binding var isPresented: Bool
    let onScanned: (String) -> Void
    let onFailure: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(parent: self)
    }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let controller = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced,
            recognizesMultipleItems: false,
            isHighFrameRateTrackingEnabled: false,
            isPinchToZoomEnabled: true,
            isGuidanceEnabled: true,
            isHighlightingEnabled: true
        )
        controller.delegate = context.coordinator
        do {
            try controller.startScanning()
        } catch {
            onFailure("当前设备无法启动二维码扫描：\(error.localizedDescription)")
        }
        return controller
    }

    func updateUIViewController(_ uiViewController: DataScannerViewController, context: Context) {}

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        private var didResolve = false
        private let parent: InviteQRCodeScannerView

        init(parent: InviteQRCodeScannerView) {
            self.parent = parent
        }

        func dataScanner(_ dataScanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            guard !didResolve else {
                return
            }

            for item in addedItems {
                guard case .barcode(let barcode) = item,
                      let payload = barcode.payloadStringValue?.trimmingCharacters(in: .whitespacesAndNewlines),
                      !payload.isEmpty else {
                    continue
                }
                didResolve = true
                parent.isPresented = false
                parent.onScanned(payload)
                return
            }
        }
    }
}
