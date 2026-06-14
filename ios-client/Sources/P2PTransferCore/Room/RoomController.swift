import Combine
import Foundation

private let resumeNegotiationTimeoutMs: UInt64 = 10_000
private let transferSendWindowHighWatermark: UInt64 = 512 * 1024
private let transferSendWindowLowWatermark: UInt64 = 128 * 1024
private let transferSendYieldChunkInterval = 8

enum RoomControllerError: Error, LocalizedError {
    case channelNotReady
    case secureChannelNotReady
    case sessionUnavailable
    case invalidLANEndpoint

    var errorDescription: String? {
        switch self {
        case .channelNotReady:
            "数据通道尚未就绪"
        case .secureChannelNotReady:
            "端到端加密握手尚未完成"
        case .sessionUnavailable:
            "当前没有可用的数据通道会话"
        case .invalidLANEndpoint:
            "当前局域网对端地址不可用"
        }
    }
}

struct RoomConnectionSnapshot: Equatable {
    var signalURL: String = ""
    var deviceName: String = ""
    var localClientID: String = ""
    var peerClientID: String = ""
    var activeRoomCode: String = ""
    var activeRoomSignalURL: String = ""
    var activeRoomExpiresAt: Int64 = 0
    var signalingConnected: Bool = false
    var connectionType: String = "idle"
    var connectionState: String = "idle"
    var iceState: String = "new"
    var channelReady: Bool = false
    var secureChannelReady: Bool = false
    var secureChannelAlgorithm: String = SecureChannel.algorithm
    var currentIceServers: [IceServer] = []
    var connectionDiagnostics: ConnectionDiagnosticsSnapshot = .init()
    var signalProbe: SignalProbeSnapshot = .init()
    var lanReceiverState: LanReceiverState = .init()
    var nearbyPeers: [LanDiscoveredPeer] = []
    var remoteDirectoryPath: String = ""
    var remoteDirectoryShareName: String = ""
    var remoteDirectoryEntries: [RemoteDirectoryEntrySnapshot] = []
    var remoteDirectoryLoading: Bool = false
    var remoteDirectoryError: String = ""
    var remoteDirectoryLastUpdatedAt: Int64 = 0
    var remotePullStatus: String = ""
    var outgoingQueue: [OutgoingQueueItemSnapshot] = []
    var outgoingTransfer: TransferProgressSnapshot?
    var incomingTransfer: TransferProgressSnapshot?
    var latestReceivedFile: ReceivedFileSummary?
    var transferHistoryCount: Int = 0
    var feedbackLevel: String = "neutral"
    var feedbackTitle: String = "准备就绪"
    var feedbackMessage: String = "先填写信令地址，再创建房间或加入房间。"
    var feedbackHint: String = "同 WiFi 可走局域网本地模式；跨网走信令 + STUN 公网直连。"
    var lastError: String = ""
}

@MainActor
final class RoomController: NSObject, ObservableObject {
    @Published private(set) var snapshot: RoomConnectionSnapshot
    @Published private(set) var logs: [String] = []

    private let secureChannel = SecureChannel()
    private let webRTCFactory: WebRTCSessionFactoryProtocol
    private let lanPeerID: String
    private let lanDiscoveryService: LanDiscoveryService
    private let lanSignalServer: LanSignalServer
    private let runtimeStore = TransferRuntimeStore()
    private var signalingClient: SignalingClient?
    private var session: WebRTCSessionProtocol?
    private var transferHistory: [TransferHistoryEntry] = []
    private var activeOutgoingDescriptor: OutgoingTransferDescriptor?
    private var pendingOutgoingQueue: [OutgoingTransferDescriptor] = []
    private var activeIncomingState: IncomingTransferState?
    private var latestReceivedArtifact: ReceivedFileArtifact?
    private var pendingOutgoingResumeTask: Task<Void, Never>?
    private var lanReceiverSession: LanPairingSession?
    private var lanReceiverRefreshTask: Task<Void, Never>?
    private var pendingRemoteDirectoryRequestID = ""
    private var pendingRemotePullRequestID = ""

    init(deviceName: String = "iPhone \(UUID().uuidString.prefix(6))", webRTCFactory: WebRTCSessionFactoryProtocol = DefaultWebRTCSessionFactory()) {
        let peerID = UUID().uuidString
        let discoveryService = LanDiscoveryService(peerID: peerID)
        let signalServer = LanSignalServer()
        self.lanPeerID = peerID
        self.lanDiscoveryService = discoveryService
        self.lanSignalServer = signalServer
        self.snapshot = RoomConnectionSnapshot(deviceName: deviceName)
        self.webRTCFactory = webRTCFactory
        super.init()
        discoveryService.listener = self
        signalServer.offerHandler = { [weak self] request in
            guard let self else { throw RoomControllerError.sessionUnavailable }
            try await self.refreshLanReceiverSession(reason: "accepted")
            return try await self.acceptIncomingLanOffer(request)
        }
        restorePersistedRuntimeState()
    }

    deinit {
        lanReceiverRefreshTask?.cancel()
        lanDiscoveryService.stop()
        lanSignalServer.stop()
    }

    func hasLatestReceivedFile() -> Bool { snapshot.latestReceivedFile != nil }
    func latestReceivedFileName() -> String { snapshot.latestReceivedFile?.name ?? "" }

    func updateSignalProbe(_ signalProbe: SignalProbeSnapshot) {
        snapshot.signalProbe = signalProbe
    }

    func createRoom(signalURL: String, deviceName: String) async {
        do {
            let normalizedSignalURL = ProtocolFormats.normalizeSignalURL(signalURL)
            guard !normalizedSignalURL.isEmpty else { throw ProtocolFormats.ProtocolError.invalidSignalURL }
            snapshot.signalURL = normalizedSignalURL
            snapshot.deviceName = deviceName.isEmpty ? snapshot.deviceName : deviceName
            snapshot.connectionType = "p2p"
            snapshot.feedbackLevel = "info"
            snapshot.feedbackTitle = "正在连接信令"
            snapshot.feedbackMessage = "正在连接 \(normalizedSignalURL) 并申请创建新房间。"
            snapshot.feedbackHint = "创建成功后会返回 6 位房间号和当前 ICE 配置。"
            snapshot.lastError = ""
            try await ensureSignalingClient(signalURL: normalizedSignalURL).createRoom(payload: CreateRoomPayload(deviceName: snapshot.deviceName))
            addLog("已向信令服务发送创建房间请求")
        } catch {
            handleControllerError(error)
        }
    }

    func joinRoom(rawInput: String, currentSignalURL: String, deviceName: String) async {
        do {
            let resolved = try PairingInviteResolver.resolve(rawValue: rawInput, currentSignalURL: currentSignalURL)
            guard ProtocolFormats.isValidRoomCode(resolved.roomID) else { throw ProtocolFormats.ProtocolError.invalidRoomCode }
            guard !resolved.signalURL.isEmpty else { throw ProtocolFormats.ProtocolError.invalidSignalURL }
            snapshot.signalURL = resolved.signalURL
            snapshot.deviceName = deviceName.isEmpty ? snapshot.deviceName : deviceName
            snapshot.connectionType = "p2p"
            snapshot.feedbackLevel = "info"
            snapshot.feedbackTitle = "正在加入房间"
            snapshot.feedbackMessage = "正在连接 \(resolved.signalURL) 并加入房间 \(resolved.roomID)。"
            snapshot.feedbackHint = "如果当前是邀请串导入，加入前会自动切换到邀请串里的信令地址。"
            snapshot.lastError = ""
            try await ensureSignalingClient(signalURL: resolved.signalURL).joinRoom(roomID: resolved.roomID)
            addLog("已发送加入房间请求：\(resolved.roomID)")
        } catch {
            handleControllerError(error)
        }
    }

    func sendPing() {
        do {
            try signalingClient?.sendPing()
            addLog("已发送信令心跳")
        } catch {
            handleControllerError(error)
        }
    }

    func startLanReceiver() async {
        do {
            let signalPort = try lanSignalServer.start()
            try await refreshLanReceiverSession(deviceName: snapshot.deviceName, signalPort: signalPort, reason: "manual")
            addLog("局域网接收器已就绪，监听端口 \(signalPort)")
        } catch {
            handleControllerError(error)
        }
    }

    func stopLanReceiver() {
        lanReceiverRefreshTask?.cancel()
        lanReceiverRefreshTask = nil
        lanReceiverSession = nil
        lanDiscoveryService.stop()
        lanSignalServer.stop()
        snapshot.lanReceiverState = .init()
        snapshot.nearbyPeers = []
        addLog("局域网接收器已停止")
    }

    func refreshLanPeers() {
        snapshot.nearbyPeers = lanDiscoveryService.listPeers()
        addLog("附近设备已刷新：\(snapshot.nearbyPeers.count) 台")
    }

    func connectLanPeer(_ peer: LanDiscoveredPeer) async {
        do {
            guard !peer.pairingToken.isEmpty, !peer.pairingCode.isEmpty else {
                throw RoomControllerError.invalidLANEndpoint
            }
            guard !ProtocolFormats.isLanPairingSessionExpired(expiresAt: peer.expiresAt) else {
                throw NSError(domain: "RoomController", code: 1, userInfo: [NSLocalizedDescriptionKey: "附近设备的局域网配对信息已过期，请等待其自动刷新后重试"])
            }

            signalingClient?.disconnect()
            signalingClient = nil
            clearActiveRemoteRoom()

            let nextSession = webRTCFactory.makeSession(iceServers: [], lanOnly: true)
            bindSession(nextSession, connectionType: "lan")
            snapshot.feedbackLevel = "info"
            snapshot.feedbackTitle = "正在发起局域网直连"
            snapshot.feedbackMessage = "正在通过同 WiFi 局域网直连 \(peer.deviceName)..."
            snapshot.feedbackHint = "当前路径不会经过公网服务端信令，只走本地握手和 host candidate。"

            let offer = try await nextSession.createOffer()
            let answer = try await postLanOffer(to: peer, offer: offer)
            addLog("已收到 \(peer.deviceName) 的本地应答，正在等待数据通道打开")
            try nextSession.acceptAnswer(answer)
            try await nextSession.waitForChannelOpen(timeoutMs: P2PProtocol.lanSignalTimeoutMs)
            addLog("\(peer.deviceName) 已接受局域网直连请求")
        } catch {
            handleConnectionFailure(error.localizedDescription)
        }
    }

    func sendFile(name: String, mimeType: String, data: Data, relativePath: String? = nil, bookmarkData: Data? = nil) {
        do {
            try ensureTransferReady()
            let descriptor = TransferUtils.createOutgoingTransfer(
                name: name,
                data: data,
                relativePath: relativePath ?? name,
                mimeType: mimeType,
                bookmarkData: bookmarkData
            )
            enqueueOutgoingDescriptor(descriptor)
        } catch {
            handleControllerError(error)
        }
    }

    func requestRemoteDirectory(_ directoryPath: String = "") {
        do {
            try ensureTransferReady()
            let requestID = UUID().uuidString
            let normalizedDirectoryPath = ProtocolFormats.normalizeTransferRelativePath(directoryPath, fallbackName: "")
            pendingRemoteDirectoryRequestID = requestID
            snapshot.remoteDirectoryLoading = true
            snapshot.remoteDirectoryError = ""
            snapshot.remotePullStatus = ""
            try session?.sendJSON(TransferControlJSONCodec.encodeFileListRequestPayload(
                FileListRequestPayload(
                    kind: .fileListRequest,
                    requestID: requestID,
                    directoryPath: normalizedDirectoryPath
                )
            ))
            addLog("已请求远端目录：\(normalizedDirectoryPath.isEmpty ? "/" : normalizedDirectoryPath)")
        } catch {
            pendingRemoteDirectoryRequestID = ""
            snapshot.remoteDirectoryLoading = false
            snapshot.remoteDirectoryError = error.localizedDescription
            handleControllerError(error)
        }
    }

    func requestRemoteFile(_ relativePath: String) {
        do {
            try ensureTransferReady()
            let requestID = UUID().uuidString
            let normalizedRelativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: "")
            pendingRemotePullRequestID = requestID
            snapshot.remotePullStatus = "已请求远端发送 \(normalizedRelativePath.isEmpty ? "目标文件" : normalizedRelativePath)"
            try session?.sendJSON(TransferControlJSONCodec.encodeFilePullRequestPayload(
                FilePullRequestPayload(
                    kind: .filePullRequest,
                    requestID: requestID,
                    relativePath: normalizedRelativePath
                )
            ))
            addLog("已请求远端发送：\(normalizedRelativePath.isEmpty ? "目标文件" : normalizedRelativePath)")
        } catch {
            handleControllerError(error)
        }
    }

    private func enqueueOutgoingDescriptor(_ descriptor: OutgoingTransferDescriptor) {
        if activeOutgoingDescriptor == nil {
            startOutgoingNegotiation(descriptor)
            return
        }

        pendingOutgoingQueue.append(descriptor)
        refreshOutgoingQueueSnapshot()
        persistOutgoingQueueState()
        addLog("已加入发送队列：\(descriptor.relativePath)")
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "文件已加入队列"
        snapshot.feedbackMessage = "当前仍有文件在发送，新的文件会排队串行继续发送。"
        snapshot.feedbackHint = "待发送队列中的文件会在上一项完成后自动继续。"
        snapshot.lastError = ""
    }

    private func startOutgoingNegotiation(_ descriptor: OutgoingTransferDescriptor) {
        activeOutgoingDescriptor = descriptor
        persistOutgoingQueueState()
        snapshot.outgoingTransfer = makeTransferProgress(
            transferID: descriptor.id,
            name: descriptor.name,
            relativePath: descriptor.relativePath,
            size: descriptor.size,
            mimeType: descriptor.mimeType,
            direction: "outgoing",
            status: "negotiating",
            transferredBytes: 0,
            currentChunk: 0,
            totalChunks: descriptor.totalChunks,
            sha256: descriptor.sha256,
            statusDetail: "正在等待接收端返回续传状态"
        )
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = snapshot.outgoingQueue.isEmpty ? "发送准备完成" : "队列正在发送下一项"
        snapshot.feedbackMessage = "已生成文件清单，正在等待接收端确认续传起点。"
        snapshot.feedbackHint = snapshot.outgoingQueue.isEmpty ? "如果对端没有历史分片，会从头开始接收当前文件。" : "当前文件发送完成后，后续排队文件会继续自动发送。"
        snapshot.lastError = ""
        do {
            try session?.sendJSON(TransferControlJSONCodec.encodeManifestPayload(
                FileManifestPayload(
                    kind: .fileManifest,
                    transferID: descriptor.id,
                    name: descriptor.name,
                    relativePath: descriptor.relativePath,
                    size: descriptor.size,
                    mimeType: descriptor.mimeType,
                    chunkSize: descriptor.chunkSize,
                    totalChunks: descriptor.totalChunks,
                    sha256: descriptor.sha256
                )
            ))
            armOutgoingResumeTimeout(descriptor: descriptor)
            addLog("已发送文件清单：\(descriptor.relativePath)")
        } catch {
            markTransferFailed(error.localizedDescription, direction: "outgoing", notifyPeer: false)
        }
    }

    private func startNextQueuedOutgoingIfPossible() {
        guard activeOutgoingDescriptor == nil else { return }
        guard snapshot.channelReady, snapshot.secureChannelReady, session != nil else { return }
        guard !pendingOutgoingQueue.isEmpty else {
            refreshOutgoingQueueSnapshot()
            return
        }
        let nextDescriptor = pendingOutgoingQueue.removeFirst()
        refreshOutgoingQueueSnapshot()
        startOutgoingNegotiation(nextDescriptor)
    }

    private func refreshOutgoingQueueSnapshot() {
        snapshot.outgoingQueue = pendingOutgoingQueue.map { descriptor in
            OutgoingQueueItemSnapshot(
                id: descriptor.id,
                name: descriptor.name,
                relativePath: descriptor.relativePath,
                size: descriptor.size,
                mimeType: descriptor.mimeType
            )
        }
    }

    func writeLatestReceivedFile(to url: URL) throws -> String {
        let artifact = try resolveLatestReceivedArtifact()
        try artifact.data.write(to: url)
        return artifact.summary.name
    }

    func disconnect() {
        disconnectInternal(updateFeedback: true, reason: "已主动断开当前房间与信令连接")
    }

    private func ensureSignalingClient(signalURL: String) async throws -> SignalingClient {
        if let signalingClient, signalingClient.isConnected(), signalingClient.url() == signalURL {
            return signalingClient
        }
        signalingClient?.disconnect()
        let client = SignalingClient()
        client.listener = self
        try await client.connect(url: signalURL)
        signalingClient = client
        return client
    }

    private func handleRoomCreated(_ payload: RoomCreatedPayload) {
        snapshot.localClientID = payload.clientID
        snapshot.activeRoomCode = payload.roomID
        snapshot.activeRoomSignalURL = snapshot.signalURL
        snapshot.activeRoomExpiresAt = payload.expiresAt
        snapshot.currentIceServers = payload.iceServers
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "房间已就绪"
        snapshot.feedbackMessage = "房间 \(payload.roomID) 正在等待另一台设备加入。"
        snapshot.feedbackHint = "让另一台客户端输入房间号或扫码后，会开始公网 P2P 打洞和直连。"
        addLog("房间已创建：\(payload.roomID)")
    }

    private func handleRoomJoined(_ payload: RoomJoinedPayload) {
        snapshot.localClientID = payload.clientID
        snapshot.activeRoomCode = payload.roomID
        snapshot.activeRoomSignalURL = snapshot.signalURL
        snapshot.activeRoomExpiresAt = payload.expiresAt
        snapshot.currentIceServers = payload.iceServers
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "已加入房间"
        snapshot.feedbackMessage = "已加入房间 \(payload.roomID)，正在等待房主发起连接。"
        snapshot.feedbackHint = "如果长时间没有进入连接阶段，检查对端是否仍在线。"
        addLog("已加入房间：\(payload.roomID)")
    }

    private func refreshLanReceiverSession(
        deviceName: String? = nil,
        signalPort: Int? = nil,
        reason: String = "manual"
    ) async throws {
        let resolvedDeviceName = (deviceName ?? snapshot.deviceName).isEmpty ? snapshot.deviceName : (deviceName ?? snapshot.deviceName)
        let resolvedPort: Int
        if let signalPort {
            resolvedPort = signalPort
        } else if let currentPort = lanSignalServer.currentPort() {
            resolvedPort = currentPort
        } else {
            resolvedPort = try lanSignalServer.start()
        }
        let session = try ProtocolFormats.createLanPairingSession()
        lanReceiverSession = session
        lanSignalServer.setReceiverSession(session)
        try lanDiscoveryService.start(
            deviceName: resolvedDeviceName,
            signalPort: resolvedPort,
            pairingToken: session.pairingToken,
            pairingCode: session.pairingCode,
            expiresAt: session.expiresAt
        )
        snapshot.deviceName = resolvedDeviceName
        snapshot.lanReceiverState = LanReceiverState(
            active: true,
            signalPort: resolvedPort,
            pairingCode: session.pairingCode,
            expiresAt: session.expiresAt
        )
        snapshot.nearbyPeers = lanDiscoveryService.listPeers()

        lanReceiverRefreshTask?.cancel()
        let delayMs = max(Int64(1_000), session.expiresAt - ProtocolFormats.nowMs())
        lanReceiverRefreshTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delayMs) * 1_000_000)
            guard let self else { return }
            try? await self.refreshLanReceiverSession(deviceName: resolvedDeviceName, signalPort: resolvedPort, reason: "expired")
        }

        if reason == "accepted" {
            addLog("局域网配对口令已在收到连接请求后自动刷新：\(session.pairingCode)")
        }
    }

    private func acceptIncomingLanOffer(_ request: LanOfferRequest) async throws -> SessionDescriptionPayload {
        signalingClient?.disconnect()
        signalingClient = nil
        clearActiveRemoteRoom()
        let nextSession = webRTCFactory.makeSession(iceServers: [], lanOnly: true)
        bindSession(nextSession, connectionType: "lan")
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "正在处理局域网请求"
        snapshot.feedbackMessage = "收到来自 \(request.offer.fromDeviceName.isEmpty ? request.remoteAddress : request.offer.fromDeviceName) 的同 WiFi 连接请求。"
        snapshot.feedbackHint = "当前路径不会经过公网服务端信令，只走本地握手和 host candidate。"
        let answer = try await nextSession.acceptOffer(SessionDescriptionPayload(sdp: request.offer.sdp))
        addLog("局域网应答已生成，准备返回给发起方")
        return answer
    }

    private func postLanOffer(to peer: LanDiscoveredPeer, offer: SessionDescriptionPayload) async throws -> SessionDescriptionPayload {
        guard !peer.address.isEmpty else { throw RoomControllerError.invalidLANEndpoint }
        var components = URLComponents()
        components.scheme = "http"
        components.host = peer.address
        components.port = peer.signalPort
        components.path = "/pair/offer"
        components.queryItems = [
            URLQueryItem(name: "token", value: peer.pairingToken),
            URLQueryItem(name: "code", value: peer.pairingCode)
        ]
        guard let url = components.url else { throw RoomControllerError.invalidLANEndpoint }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = TimeInterval(P2PProtocol.lanSignalTimeoutMs) / 1_000
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "requestId": UUID().uuidString,
            "type": "offer",
            "sdp": offer.sdp,
            "fromPeerId": lanPeerID,
            "fromDeviceName": snapshot.deviceName
        ])

        let (data, response) = try await URLSession.shared.data(for: request)
        let statusCode = (response as? HTTPURLResponse)?.statusCode ?? 0
        if !(200...299).contains(statusCode) {
            throw NSError(
                domain: "RoomController",
                code: statusCode,
                userInfo: [NSLocalizedDescriptionKey: resolveLanConnectionFailure(peer: peer, data: data)]
            )
        }

        guard let payload = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let sdp = payload["sdp"] as? String,
              !sdp.isEmpty
        else {
            throw RoomControllerError.invalidLANEndpoint
        }
        return SessionDescriptionPayload(sdp: sdp)
    }

    private func resolveLanConnectionFailure(peer: LanDiscoveredPeer, data: Data) -> String {
        guard let payload = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            return "局域网直连失败"
        }

        let error = String(describing: payload["error"] ?? "")
        switch error {
        case "pairing_expired":
            return "\(peer.deviceName) 的局域网配对口令刚刚过期，请等待其自动刷新后重试。"
        case "invalid_pairing_token", "invalid_pairing_code":
            return "\(peer.deviceName) 的局域网配对信息已刷新，请从附近设备列表重新发起连接。"
        case "receiver_busy":
            return "\(peer.deviceName) 当前正在处理另一条局域网连接，请稍后再试。"
        case "receiver_inactive":
            return "\(peer.deviceName) 当前未开启局域网接收。"
        default:
            return (payload["message"] as? String)?.isEmpty == false ? (payload["message"] as? String ?? "局域网直连失败") : "局域网直连失败"
        }
    }

    private func createRemoteOffer() async {
        do {
            let nextSession = webRTCFactory.makeSession(iceServers: snapshot.currentIceServers, lanOnly: false)
            bindSession(nextSession, connectionType: "p2p")
            snapshot.feedbackLevel = "info"
            snapshot.feedbackTitle = "正在生成 Offer"
            snapshot.feedbackMessage = "已有设备加入房间，正在生成 Offer 并等待直连数据通道..."
            snapshot.feedbackHint = "当前 iOS 端会等待 ICE 收集完成后一次性发送 Offer。"
            let offer = try await nextSession.createOffer()
            try signalingClient?.sendOffer(offer)
            addLog("Offer 已发送，正在等待对端 Answer")
            try await nextSession.waitForChannelOpen(timeoutMs: 15_000)
        } catch {
            handleConnectionFailure(error.localizedDescription)
        }
    }

    private func acceptRemoteOffer(_ payload: SessionDescriptionPayload) async {
        do {
            let nextSession = webRTCFactory.makeSession(iceServers: snapshot.currentIceServers, lanOnly: false)
            bindSession(nextSession, connectionType: "p2p")
            snapshot.feedbackLevel = "info"
            snapshot.feedbackTitle = "正在创建 Answer"
            snapshot.feedbackMessage = "已收到对端 Offer，正在创建 Answer 并协商直连数据通道..."
            snapshot.feedbackHint = "当前 iOS 端会等待 ICE 收集完成后一次性发送 Answer。"
            let answer = try await nextSession.acceptOffer(payload)
            try signalingClient?.sendAnswer(answer)
            addLog("Answer 已发送，正在等待数据通道打开")
            try await nextSession.waitForChannelOpen(timeoutMs: 15_000)
        } catch {
            handleConnectionFailure(error.localizedDescription)
        }
    }

    private func bindSession(_ nextSession: WebRTCSessionProtocol, connectionType: String) {
        resetSession()
        secureChannel.reset()
        session = nextSession
        nextSession.listener = self
        snapshot.connectionType = connectionType
        snapshot.connectionState = "connecting"
        snapshot.iceState = "new"
        snapshot.channelReady = false
        snapshot.secureChannelReady = false
        snapshot.secureChannelAlgorithm = SecureChannel.algorithm
        snapshot.lastError = ""
    }

    private func sendSecureHello() {
        do {
            let hello = HelloPayload(
                deviceName: snapshot.deviceName,
                sentAt: ProtocolFormats.nowMs(),
                crypto: secureChannel.createHelloPayload()
            )
            try session?.sendJSON(TransferControlJSONCodec.encodeHelloPayload(hello))
            addLog("已发送端到端加密 Hello")
        } catch {
            handleControllerError(error)
        }
    }

    private func handlePeerControlMessage(_ rawMessage: String) {
        do {
            switch try TransferControlJSONCodec.decodeMessage(rawMessage) {
            case .hello(let payload):
                try handleSecureHello(payload)
            case .fileManifest(let payload):
                try handleIncomingManifest(payload)
            case .fileResumeRequest(let payload):
                handleOutgoingResumeRequest(payload)
            case .fileResumeAck(let payload):
                handleIncomingResumeAck(payload)
            case .fileComplete(let payload):
                try finalizeIncomingTransfer(payload)
            case .fileError(let payload):
                handlePeerTransferError(payload)
            case .fileListRequest(let payload):
                handleRemoteDirectoryRequest(payload)
            case .fileListResponse(let payload):
                handleRemoteDirectoryResponse(payload)
            case .filePullRequest(let payload):
                handleRemoteFilePullRequest(payload)
            case .filePullResponse(let payload):
                handleRemoteFilePullResponse(payload)
            case .unknown(let kind):
                addLog("已忽略未识别的对端控制消息：\(kind)")
            }
        } catch {
            handleControllerError(error)
        }
    }

    private func handleRemoteDirectoryRequest(_ payload: FileListRequestPayload) {
        respondRemoteDirectoryRequest(
            requestID: payload.requestID,
            directoryPath: payload.directoryPath,
            shareName: "",
            entries: [],
            error: "当前 iOS 端第一阶段还不支持作为共享目录宿主"
        )
    }

    private func handleRemoteDirectoryResponse(_ payload: FileListResponsePayload) {
        if !pendingRemoteDirectoryRequestID.isEmpty && payload.requestID != pendingRemoteDirectoryRequestID {
            return
        }

        pendingRemoteDirectoryRequestID = ""
        snapshot.remoteDirectoryPath = ProtocolFormats.normalizeTransferRelativePath(payload.directoryPath, fallbackName: "")
        snapshot.remoteDirectoryShareName = payload.shareName
        snapshot.remoteDirectoryEntries = payload.entries.map { entry in
            RemoteDirectoryEntrySnapshot(
                id: entry.relativePath,
                name: entry.name,
                relativePath: ProtocolFormats.normalizeTransferRelativePath(entry.relativePath, fallbackName: entry.name),
                entryType: entry.entryType,
                size: entry.size,
                mimeType: entry.mimeType,
                modifiedAt: entry.modifiedAt
            )
        }
        snapshot.remoteDirectoryLoading = false
        snapshot.remoteDirectoryError = payload.error
        snapshot.remoteDirectoryLastUpdatedAt = ProtocolFormats.nowMs()

        if !payload.error.isEmpty {
            addLog("远端目录请求失败：\(payload.error)")
            return
        }

        let pathText = ProtocolFormats.normalizeTransferRelativePath(payload.directoryPath, fallbackName: "")
        addLog("已收到远端目录 \(pathText.isEmpty ? "/" : pathText)，共 \(payload.entries.count) 个条目")
    }

    private func handleRemoteFilePullRequest(_ payload: FilePullRequestPayload) {
        respondRemoteFilePullRequest(
            requestID: payload.requestID,
            relativePath: payload.relativePath,
            accepted: false,
            message: "当前 iOS 端第一阶段还不支持作为共享目录宿主"
        )
    }

    private func handleRemoteFilePullResponse(_ payload: FilePullResponsePayload) {
        if !pendingRemotePullRequestID.isEmpty && payload.requestID != pendingRemotePullRequestID {
            return
        }

        pendingRemotePullRequestID = ""
        let statusMessage = payload.message.isEmpty ? (payload.accepted ? "远端已接受拉取请求" : "远端拒绝了拉取请求") : payload.message
        snapshot.remotePullStatus = statusMessage
        addLog("远端拉取响应：\(statusMessage)")
    }

    private func respondRemoteDirectoryRequest(
        requestID: String,
        directoryPath: String,
        shareName: String,
        entries: [SharedDirectoryEntryPayload],
        error: String
    ) {
        do {
            try session?.sendJSON(TransferControlJSONCodec.encodeFileListResponsePayload(
                FileListResponsePayload(
                    kind: .fileListResponse,
                    requestID: requestID,
                    directoryPath: ProtocolFormats.normalizeTransferRelativePath(directoryPath, fallbackName: ""),
                    shareName: shareName,
                    entries: entries,
                    error: error
                )
            ))
        } catch {
            addLog("响应远端目录请求失败：\(error.localizedDescription)")
        }
    }

    private func respondRemoteFilePullRequest(
        requestID: String,
        relativePath: String,
        accepted: Bool,
        message: String
    ) {
        do {
            try session?.sendJSON(TransferControlJSONCodec.encodeFilePullResponsePayload(
                FilePullResponsePayload(
                    kind: .filePullResponse,
                    requestID: requestID,
                    relativePath: ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: ""),
                    accepted: accepted,
                    message: message
                )
            ))
        } catch {
            addLog("响应远端拉取请求失败：\(error.localizedDescription)")
        }
    }

    private func handleSecureHello(_ payload: HelloPayload) throws {
        try secureChannel.acceptHelloPayload(payload.crypto)
        addLog("对端握手：\(payload.deviceName)")
        if secureChannel.isReady() {
            snapshot.secureChannelReady = true
            snapshot.secureChannelAlgorithm = payload.crypto.algorithm
            snapshot.feedbackLevel = "success"
            snapshot.feedbackTitle = "P2P 会话已连通"
            snapshot.feedbackMessage = "数据通道和端到端加密都已就绪，可以直接发送或接收文件。"
            snapshot.feedbackHint = "当前 iOS 端已完成信令、WebRTC、ECDH+HKDF+AES-GCM 与文件控制协议主链路。"
            refreshConnectionDiagnostics()
            startNextQueuedOutgoingIfPossible()
        }
    }

    private func handleIncomingManifest(_ payload: FileManifestPayload) throws {
        guard snapshot.secureChannelReady else { throw SecureChannelError.handshakeNotReady }
        let manifest = TransferManifest(
            transferID: payload.transferID,
            name: payload.name,
            relativePath: payload.relativePath,
            size: payload.size,
            mimeType: payload.mimeType,
            chunkSize: payload.chunkSize,
            totalChunks: payload.totalChunks,
            sha256: payload.sha256
        )
        var incoming = activeIncomingState
        var resumeFromChunk = 0
        var receivedBytes: Int64 = 0
        let statusDetail: String

        if TransferUtils.canResumeIncomingTransfer(incoming, manifest: manifest) {
            let previous = incoming!
            let summary = TransferUtils.summarizeReceivedChunks(previous.receivedChunks, totalSize: previous.size)
            incoming = TransferUtils.createIncomingTransfer(manifest)
            incoming?.receivedChunks = previous.receivedChunks
            incoming?.receivedBytes = previous.receivedBytes
            incoming?.status = "negotiating"
            activeIncomingState = incoming
            if let incoming {
                runtimeStore.persistIncomingTransferSnapshot(incoming)
            }
            resumeFromChunk = summary.resumeFromChunk
            receivedBytes = summary.receivedBytes
            statusDetail = receivedBytes > 0 ? "正在协商从 \(TransferUtils.formatBytes(receivedBytes)) 处续传" : "正在协商传输起点"
            addLog("可从 \(TransferUtils.formatBytes(receivedBytes)) 处继续接收：\(manifest.relativePath)")
        } else {
            if let restored = runtimeStore.loadIncomingTransfer(manifest: manifest) {
                incoming = restored
                activeIncomingState = restored
                let summary = TransferUtils.summarizeReceivedChunks(restored.receivedChunks, totalSize: restored.size)
                resumeFromChunk = summary.resumeFromChunk
                receivedBytes = summary.receivedBytes
                statusDetail = receivedBytes > 0 ? "检测到重启前进度，正在协商从 \(TransferUtils.formatBytes(receivedBytes)) 处续传" : "正在协商传输起点"
                addLog("已恢复上次中断的接收进度：\(manifest.relativePath)")
            } else {
                runtimeStore.clearIncomingTransfer()
                incoming = TransferUtils.createIncomingTransfer(manifest)
                incoming?.status = "negotiating"
                activeIncomingState = incoming
                if let incoming {
                    runtimeStore.persistIncomingTransferSnapshot(incoming)
                }
                statusDetail = "正在协商传输起点"
                addLog("收到文件：\(manifest.relativePath)（\(TransferUtils.formatBytes(manifest.size))）")
            }
        }

        snapshot.incomingTransfer = makeTransferProgress(
            transferID: manifest.transferID,
            name: manifest.name,
            relativePath: manifest.relativePath,
            size: manifest.size,
            mimeType: manifest.mimeType,
            direction: "incoming",
            status: "negotiating",
            transferredBytes: receivedBytes,
            currentChunk: resumeFromChunk,
            totalChunks: manifest.totalChunks,
            sha256: manifest.sha256,
            statusDetail: statusDetail,
            resumeFromChunk: resumeFromChunk,
            resumedBytes: receivedBytes
        )
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "收到文件清单"
        snapshot.feedbackMessage = "已收到 \(manifest.name) 的文件清单，正在协商续传进度。"
        snapshot.feedbackHint = "确认续传起点后，数据通道会直接接收加密分片。"
        snapshot.lastError = ""
        try session?.sendJSON(TransferControlJSONCodec.encodeResumeRequestPayload(
            FileResumeRequestPayload(
                kind: .fileResumeRequest,
                transferID: manifest.transferID,
                name: manifest.name,
                relativePath: manifest.relativePath,
                size: manifest.size,
                sha256: manifest.sha256,
                resumeFromChunk: resumeFromChunk,
                receivedBytes: receivedBytes
            )
        ))
    }

    private func handleOutgoingResumeRequest(_ payload: FileResumeRequestPayload) {
        guard let descriptor = activeOutgoingDescriptor else {
            addLog("已忽略未预期的续传请求")
            return
        }
        let fingerprint = TransferUtils.buildTransferFingerprint(sha256: payload.sha256, size: payload.size, relativePath: payload.relativePath, name: payload.name)
        let currentFingerprint = TransferUtils.buildTransferFingerprint(sha256: descriptor.sha256, size: descriptor.size, relativePath: descriptor.relativePath, name: descriptor.name)
        guard fingerprint == currentFingerprint else {
            addLog("已忽略与当前文件不匹配的续传请求")
            return
        }
        startOutgoingTransfer(descriptor: descriptor, resumeFromChunk: payload.resumeFromChunk, receivedBytes: payload.receivedBytes)
    }

    private func handleIncomingResumeAck(_ payload: FileResumeAckPayload) {
        guard let current = activeIncomingState, current.id == payload.transferID else {
            addLog("已忽略与当前接收任务不匹配的续传确认")
            return
        }
        activeIncomingState?.status = "receiving"
        if let incomingTransfer = snapshot.incomingTransfer {
            snapshot.incomingTransfer = updateTransferProgress(
                base: incomingTransfer,
                status: "receiving",
                transferredBytes: max(current.receivedBytes, payload.receivedBytes),
                currentChunk: max(current.receivedChunks.count, payload.resumeFromChunk),
                statusDetail: payload.receivedBytes > 0 ? "已确认从 \(TransferUtils.formatBytes(payload.receivedBytes)) 处继续接收" : "已确认从头开始接收",
                resumeFromChunk: payload.resumeFromChunk,
                resumedBytes: payload.receivedBytes
            )
        }
    }

    private func handleIncomingBinaryChunk(_ data: Data) {
        guard var current = activeIncomingState else {
            addLog("收到二进制分片，但当前没有活跃接收任务")
            return
        }
        do {
            guard snapshot.secureChannelReady else { throw SecureChannelError.handshakeNotReady }
            let decryptedChunk = try secureChannel.decryptChunk(buffer: data, transferID: current.id, expectedChunkIndex: current.receivedChunks.count + 1)
            current.receivedChunks.append(decryptedChunk.bytes)
            current.receivedBytes = min(current.size, current.receivedBytes + Int64(decryptedChunk.bytes.count))
            current.status = "receiving"
            activeIncomingState = current
            runtimeStore.appendIncomingChunk(state: current, chunk: decryptedChunk.bytes)
            if let incomingTransfer = snapshot.incomingTransfer {
                snapshot.incomingTransfer = updateTransferProgress(
                    base: incomingTransfer,
                    status: "receiving",
                    transferredBytes: current.receivedBytes,
                    currentChunk: decryptedChunk.chunkIndex,
                    statusDetail: "正在接收分片 \(decryptedChunk.chunkIndex) / \(current.totalChunks)"
                )
            }
        } catch {
            markTransferFailed(error.localizedDescription, direction: "incoming", notifyPeer: false)
            addLog("接收分片失败：\(error.localizedDescription)")
        }
    }

    private func finalizeIncomingTransfer(_ payload: FileCompletePayload) throws {
        guard var current = activeIncomingState, current.id == payload.transferID else {
            addLog("收到文件完成通知，但当前没有匹配的接收任务")
            return
        }
        do {
            if let incomingTransfer = snapshot.incomingTransfer {
                snapshot.incomingTransfer = updateTransferProgress(
                    base: incomingTransfer,
                    status: "verifying",
                    transferredBytes: current.receivedBytes,
                    currentChunk: current.receivedChunks.count,
                    statusDetail: "正在校验 SHA-256"
                )
            }
            let mergedData = TransferUtils.mergeChunks(current.receivedChunks, expectedSize: current.size)
            guard Int64(mergedData.count) == current.size else {
                throw CocoaError(.fileReadTooLarge)
            }
            let digest = TransferUtils.digest(data: mergedData)
            guard digest == current.sha256 else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let cachedFile = try cacheReceivedFile(transfer: current, data: mergedData)
            let completedAtMs = ProtocolFormats.nowMs()
            let summary = ReceivedFileSummary(
                transferID: current.id,
                name: current.name,
                relativePath: current.relativePath,
                size: current.size,
                mimeType: current.mimeType,
                sha256: digest,
                cachedPath: cachedFile.path,
                completedAtMs: completedAtMs
            )
            latestReceivedArtifact = ReceivedFileArtifact(summary: summary, data: mergedData)
            runtimeStore.clearIncomingTransfer()
            current.receivedChunks.removeAll()
            current.verified = true
            current.status = "completed"
            activeIncomingState = current
            transferHistory.append(TransferUtils.createTransferHistoryEntry(
                id: current.id,
                name: current.name,
                relativePath: current.relativePath,
                size: current.size,
                mimeType: current.mimeType,
                direction: "received",
                verified: true,
                sha256: digest,
                completedAtMs: completedAtMs,
                savedPath: cachedFile.path,
                cachedLocally: true
            ))
            persistTransferHistoryState()
            runtimeStore.persistLatestReceivedFile(summary)
            if let incomingTransfer = snapshot.incomingTransfer {
                snapshot.incomingTransfer = updateTransferProgress(
                    base: incomingTransfer,
                    status: "completed",
                    transferredBytes: current.size,
                    currentChunk: current.totalChunks,
                    statusDetail: "校验完成，可导出到本地",
                    completedAtMs: completedAtMs,
                    verified: true
                )
            }
            snapshot.latestReceivedFile = summary
            snapshot.transferHistoryCount = transferHistory.count
            snapshot.feedbackLevel = "success"
            snapshot.feedbackTitle = "文件接收完成"
            snapshot.feedbackMessage = "已完成 \(current.name) 的接收与校验，可直接导出到本地。"
            snapshot.feedbackHint = "当前文件已经写入应用缓存目录，也可以通过“导出最近接收文件”保存到指定位置。"
            addLog("文件已接收并校验完成：\(current.relativePath)")
        } catch {
            markTransferFailed(error.localizedDescription, direction: "incoming", notifyPeer: false)
            addLog("文件校验失败：\(error.localizedDescription)")
        }
    }

    private func armOutgoingResumeTimeout(descriptor: OutgoingTransferDescriptor) {
        pendingOutgoingResumeTask?.cancel()
        pendingOutgoingResumeTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: resumeNegotiationTimeoutMs * 1_000_000)
            guard let self, self.activeOutgoingDescriptor?.id == descriptor.id else { return }
            self.addLog("续传协商超时，按从头发送继续")
            self.startOutgoingTransfer(descriptor: descriptor, resumeFromChunk: 0, receivedBytes: 0)
        }
    }

    private func startOutgoingTransfer(descriptor: OutgoingTransferDescriptor, resumeFromChunk: Int, receivedBytes: Int64) {
        pendingOutgoingResumeTask?.cancel()
        let normalizedResumeFromChunk = min(max(0, resumeFromChunk), descriptor.totalChunks)
        let normalizedReceivedBytes = min(
            descriptor.size,
            max(
                0,
                receivedBytes > 0 ? receivedBytes : Int64(normalizedResumeFromChunk * descriptor.chunkSize)
            )
        )
        do {
            try session?.sendJSON(TransferControlJSONCodec.encodeResumeAckPayload(
                FileResumeAckPayload(
                    kind: .fileResumeAck,
                    transferID: descriptor.id,
                    name: descriptor.name,
                    relativePath: descriptor.relativePath,
                    size: descriptor.size,
                    sha256: descriptor.sha256,
                    resumeFromChunk: normalizedResumeFromChunk,
                    receivedBytes: normalizedReceivedBytes
                )
            ))
        } catch {
            handleControllerError(error)
            return
        }
        if let outgoingTransfer = snapshot.outgoingTransfer {
            snapshot.outgoingTransfer = updateTransferProgress(
                base: outgoingTransfer,
                status: "sending",
                transferredBytes: normalizedReceivedBytes,
                currentChunk: normalizedResumeFromChunk,
                statusDetail: normalizedReceivedBytes > 0 ? "从 \(TransferUtils.formatBytes(normalizedReceivedBytes)) 处继续发送" : "从头开始发送",
                resumeFromChunk: normalizedResumeFromChunk,
                resumedBytes: normalizedReceivedBytes
            )
        }
        snapshot.feedbackLevel = "info"
        snapshot.feedbackTitle = "正在发送文件"
        snapshot.feedbackMessage = "发送端已确认续传起点，正在通过加密分片发送文件。"
        snapshot.feedbackHint = "发送过程中会根据 DataChannel 缓冲区自动节流。"
        addLog(normalizedReceivedBytes > 0 ? "继续发送 \(descriptor.relativePath)，已复用 \(TransferUtils.formatBytes(normalizedReceivedBytes))" : "从头开始发送 \(descriptor.relativePath)")

        Task { [weak self] in
            await self?.performOutgoingTransfer(descriptor: descriptor, startOffset: Int(normalizedReceivedBytes), resumeFromChunk: normalizedResumeFromChunk)
        }
    }

    private func performOutgoingTransfer(descriptor: OutgoingTransferDescriptor, startOffset: Int, resumeFromChunk: Int) async {
        guard let session else { return }
        var yieldedChunks = 0
        var offset = startOffset
        var lastChunkIndex = resumeFromChunk
        do {
            while offset < descriptor.data.count {
                let end = min(offset + descriptor.chunkSize, descriptor.data.count)
                let chunkIndex = offset / descriptor.chunkSize + 1
                let chunk = descriptor.data.subdata(in: offset..<end)
                let encryptedChunk = try secureChannel.encryptChunk(buffer: chunk, transferID: descriptor.id, chunkIndex: chunkIndex)
                try session.sendBinary(encryptedChunk)
                lastChunkIndex = chunkIndex
                if let outgoingTransfer = snapshot.outgoingTransfer {
                    snapshot.outgoingTransfer = updateTransferProgress(
                        base: outgoingTransfer,
                        status: "sending",
                        transferredBytes: Int64(end),
                        currentChunk: chunkIndex,
                        statusDetail: "正在发送分片 \(chunkIndex) / \(descriptor.totalChunks)"
                    )
                }
                if session.bufferedAmount() > transferSendWindowHighWatermark {
                    try await session.waitForBufferedAmountLow(limitBytes: transferSendWindowLowWatermark, timeoutMs: 10_000)
                }
                yieldedChunks += 1
                if yieldedChunks >= transferSendYieldChunkInterval {
                    yieldedChunks = 0
                    try await Task.sleep(nanoseconds: 8_000_000)
                }
                offset = end
            }
            try session.sendJSON(TransferControlJSONCodec.encodeFileCompletePayload(
                FileCompletePayload(kind: .fileComplete, transferID: descriptor.id, size: descriptor.size, sha256: descriptor.sha256)
            ))
            let completedAtMs = ProtocolFormats.nowMs()
            transferHistory.append(TransferUtils.createTransferHistoryEntry(
                id: descriptor.id,
                name: descriptor.name,
                relativePath: descriptor.relativePath,
                size: descriptor.size,
                mimeType: descriptor.mimeType,
                direction: "sent",
                verified: true,
                sha256: descriptor.sha256,
                completedAtMs: completedAtMs
            ))
            persistTransferHistoryState()
            if let outgoingTransfer = snapshot.outgoingTransfer {
                snapshot.outgoingTransfer = updateTransferProgress(
                    base: outgoingTransfer,
                    status: "completed",
                    transferredBytes: descriptor.size,
                    currentChunk: max(lastChunkIndex, descriptor.totalChunks),
                    statusDetail: "发送完成",
                    completedAtMs: completedAtMs,
                    verified: true
                )
            }
            snapshot.transferHistoryCount = transferHistory.count
            snapshot.feedbackLevel = "success"
            snapshot.feedbackTitle = "文件发送完成"
            snapshot.feedbackMessage = "已完成 \(descriptor.name) 的发送，对端将继续做完整性校验。"
            snapshot.feedbackHint = "如果对端已完成校验，就可以直接导出到本地。"
            activeOutgoingDescriptor = nil
            persistOutgoingQueueState()
            addLog("文件发送完成：\(descriptor.relativePath)")
            startNextQueuedOutgoingIfPossible()
        } catch {
            markTransferFailed(error.localizedDescription, direction: "outgoing")
        }
    }

    private func handlePeerTransferError(_ payload: FileErrorPayload) {
        let direction = (snapshot.outgoingTransfer?.status == "negotiating" || snapshot.outgoingTransfer?.status == "sending") ? "outgoing" : "incoming"
        markTransferFailed(payload.message, direction: direction, notifyPeer: false)
        addLog("对端传输报错：\(payload.message)")
    }

    private func refreshConnectionDiagnostics() {
        snapshot.connectionDiagnostics = session?.getConnectionDiagnosticsSnapshot() ?? .init()
    }

    private func clearActiveRemoteRoom() {
        snapshot.activeRoomCode = ""
        snapshot.activeRoomSignalURL = ""
        snapshot.activeRoomExpiresAt = 0
        snapshot.peerClientID = ""
    }

    private func clearRemoteDirectoryBrowser() {
        pendingRemoteDirectoryRequestID = ""
        pendingRemotePullRequestID = ""
        snapshot.remoteDirectoryPath = ""
        snapshot.remoteDirectoryShareName = ""
        snapshot.remoteDirectoryEntries = []
        snapshot.remoteDirectoryLoading = false
        snapshot.remoteDirectoryError = ""
        snapshot.remoteDirectoryLastUpdatedAt = 0
        snapshot.remotePullStatus = ""
    }

    private func resetSession() {
        pendingOutgoingResumeTask?.cancel()
        session?.close()
        session = nil
        secureChannel.reset()
        if let activeOutgoingDescriptor {
            pendingOutgoingQueue.removeAll { $0.id == activeOutgoingDescriptor.id }
            pendingOutgoingQueue.insert(activeOutgoingDescriptor, at: 0)
        }
        activeOutgoingDescriptor = nil
        if !pendingOutgoingQueue.isEmpty {
            refreshOutgoingQueueSnapshot()
        }
        persistOutgoingQueueState()
        snapshot.connectionState = "idle"
        snapshot.iceState = "new"
        snapshot.channelReady = false
        snapshot.secureChannelReady = false
        snapshot.connectionDiagnostics = .init()
        clearRemoteDirectoryBrowser()
    }

    private func disconnectInternal(updateFeedback: Bool, reason: String) {
        resetSession()
        signalingClient?.disconnect()
        signalingClient = nil
        snapshot.activeRoomCode = ""
        snapshot.activeRoomSignalURL = ""
        snapshot.activeRoomExpiresAt = 0
        snapshot.peerClientID = ""
        snapshot.signalURL = ""
        snapshot.signalingConnected = false
        snapshot.localClientID = ""
        snapshot.currentIceServers = []
        snapshot.connectionType = "idle"
        snapshot.lastError = ""
        if updateFeedback {
            snapshot.feedbackLevel = "neutral"
            snapshot.feedbackTitle = "已断开"
            snapshot.feedbackMessage = reason
            snapshot.feedbackHint = "可以重新创建房间，或输入邀请码再次加入。"
            addLog(reason)
        }
    }

    private func handleConnectionFailure(_ message: String) {
        let failedConnectionType = snapshot.connectionType
        resetSession()
        snapshot.connectionType = "failed"
        snapshot.lastError = message
        snapshot.feedbackLevel = "warning"
        snapshot.feedbackTitle = failedConnectionType == "lan" ? "局域网直连未成功建立" : "公网直连未成功建立"
        snapshot.feedbackMessage = message
        snapshot.feedbackHint = failedConnectionType == "lan"
            ? "先检查两台设备是否在同一 WiFi、是否都开启了局域网接收，以及配对码是否刚刚刷新。"
            : "先检查房间、信令和当前网络环境；如果两台设备在同一 WiFi，可后续优先切换到局域网直连。"
        addLog("连接失败：\(message)")
    }

    private func ensureTransferReady() throws {
        guard snapshot.channelReady else { throw RoomControllerError.channelNotReady }
        guard snapshot.secureChannelReady else { throw RoomControllerError.secureChannelNotReady }
        guard session != nil else { throw RoomControllerError.sessionUnavailable }
    }

    private func makeTransferProgress(
        transferID: String,
        name: String,
        relativePath: String,
        size: Int64,
        mimeType: String,
        direction: String,
        status: String,
        transferredBytes: Int64,
        currentChunk: Int,
        totalChunks: Int,
        sha256: String,
        statusDetail: String = "",
        resumeFromChunk: Int = 0,
        resumedBytes: Int64 = 0,
        startedAtMs: Int64 = ProtocolFormats.nowMs(),
        completedAtMs: Int64 = 0,
        verified: Bool = false,
        error: String = ""
    ) -> TransferProgressSnapshot {
        updateTransferProgress(
            base: TransferProgressSnapshot(
                transferID: transferID,
                name: name,
                relativePath: ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName: name),
                size: size,
                mimeType: mimeType.isEmpty ? "application/octet-stream" : mimeType,
                direction: direction,
                status: status,
                transferredBytes: transferredBytes,
                currentChunk: currentChunk,
                totalChunks: totalChunks,
                sha256: sha256,
                statusDetail: statusDetail,
                speedBytesPerSecond: 0,
                remainingSeconds: nil,
                resumeFromChunk: resumeFromChunk,
                resumedBytes: resumedBytes,
                startedAtMs: startedAtMs,
                completedAtMs: completedAtMs,
                error: error,
                verified: verified
            ),
            status: status,
            transferredBytes: transferredBytes,
            currentChunk: currentChunk,
            statusDetail: statusDetail,
            resumeFromChunk: resumeFromChunk,
            resumedBytes: resumedBytes,
            completedAtMs: completedAtMs,
            verified: verified,
            error: error
        )
    }

    private func updateTransferProgress(
        base: TransferProgressSnapshot,
        status: String,
        transferredBytes: Int64,
        currentChunk: Int,
        statusDetail: String,
        resumeFromChunk: Int? = nil,
        resumedBytes: Int64? = nil,
        completedAtMs: Int64? = nil,
        verified: Bool? = nil,
        error: String? = nil
    ) -> TransferProgressSnapshot {
        let normalizedTransferredBytes = min(base.size, max(0, transferredBytes))
        let startedAtMs = base.startedAtMs > 0 ? base.startedAtMs : ProtocolFormats.nowMs()
        let elapsedMs = max(1, ProtocolFormats.nowMs() - startedAtMs)
        let baselineResumedBytes = resumedBytes ?? base.resumedBytes
        let bytesSinceResume = max(0, normalizedTransferredBytes - baselineResumedBytes)
        let speedBytesPerSecond: Double = ["sending", "receiving", "verifying", "completed"].contains(status) ? Double(bytesSinceResume) / (Double(elapsedMs) / 1_000) : 0
        let remainingSeconds: Double? = status == "completed" ? 0 : (status == "failed" ? nil : TransferUtils.estimateRemainingSeconds(bytesTransferred: normalizedTransferredBytes, totalBytes: base.size, bytesPerSecond: speedBytesPerSecond))
        return TransferProgressSnapshot(
            transferID: base.transferID,
            name: base.name,
            relativePath: base.relativePath,
            size: base.size,
            mimeType: base.mimeType,
            direction: base.direction,
            status: status,
            transferredBytes: normalizedTransferredBytes,
            currentChunk: currentChunk,
            totalChunks: base.totalChunks,
            sha256: base.sha256,
            statusDetail: statusDetail,
            speedBytesPerSecond: speedBytesPerSecond,
            remainingSeconds: remainingSeconds,
            resumeFromChunk: resumeFromChunk ?? base.resumeFromChunk,
            resumedBytes: baselineResumedBytes,
            startedAtMs: startedAtMs,
            completedAtMs: completedAtMs ?? base.completedAtMs,
            error: error ?? base.error,
            verified: verified ?? base.verified
        )
    }

    private func cacheReceivedFile(transfer: IncomingTransferState, data: Data) throws -> URL {
        let safeName = transfer.name.replacingOccurrences(of: #"[^A-Za-z0-9._-]"#, with: "_", options: .regularExpression)
        let directory = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
            .appendingPathComponent("received-cache", isDirectory: true) ?? FileManager.default.temporaryDirectory.appendingPathComponent("received-cache", isDirectory: true)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent("\(transfer.id)-\(safeName)")
        try data.write(to: url)
        return url
    }

    private func markTransferFailed(_ message: String, direction: String, notifyPeer: Bool = true) {
        if direction == "outgoing" {
            activeOutgoingDescriptor = nil
            if let outgoingTransfer = snapshot.outgoingTransfer {
                snapshot.outgoingTransfer = TransferProgressSnapshot(
                    transferID: outgoingTransfer.transferID,
                    name: outgoingTransfer.name,
                    relativePath: outgoingTransfer.relativePath,
                    size: outgoingTransfer.size,
                    mimeType: outgoingTransfer.mimeType,
                    direction: outgoingTransfer.direction,
                    status: "failed",
                    transferredBytes: outgoingTransfer.transferredBytes,
                    currentChunk: outgoingTransfer.currentChunk,
                    totalChunks: outgoingTransfer.totalChunks,
                    sha256: outgoingTransfer.sha256,
                    statusDetail: message,
                    speedBytesPerSecond: outgoingTransfer.speedBytesPerSecond,
                    remainingSeconds: nil,
                    resumeFromChunk: outgoingTransfer.resumeFromChunk,
                    resumedBytes: outgoingTransfer.resumedBytes,
                    startedAtMs: outgoingTransfer.startedAtMs,
                    completedAtMs: outgoingTransfer.completedAtMs,
                    error: message,
                    verified: outgoingTransfer.verified
                )
            }
            snapshot.feedbackLevel = "error"
            snapshot.feedbackTitle = "发送失败"
            snapshot.feedbackMessage = message
            snapshot.feedbackHint = "重新连通后可再次选择同一文件发起传输。"
            snapshot.lastError = message
            if notifyPeer {
                try? session?.sendJSON(TransferControlJSONCodec.encodeFileErrorPayload(FileErrorPayload(message: message)))
            }
            persistOutgoingQueueState()
            startNextQueuedOutgoingIfPossible()
            return
        }
        if let incomingTransfer = snapshot.incomingTransfer {
            snapshot.incomingTransfer = TransferProgressSnapshot(
                transferID: incomingTransfer.transferID,
                name: incomingTransfer.name,
                relativePath: incomingTransfer.relativePath,
                size: incomingTransfer.size,
                mimeType: incomingTransfer.mimeType,
                direction: incomingTransfer.direction,
                status: "failed",
                transferredBytes: incomingTransfer.transferredBytes,
                currentChunk: incomingTransfer.currentChunk,
                totalChunks: incomingTransfer.totalChunks,
                sha256: incomingTransfer.sha256,
                statusDetail: message,
                speedBytesPerSecond: incomingTransfer.speedBytesPerSecond,
                remainingSeconds: nil,
                resumeFromChunk: incomingTransfer.resumeFromChunk,
                resumedBytes: incomingTransfer.resumedBytes,
                startedAtMs: incomingTransfer.startedAtMs,
                completedAtMs: incomingTransfer.completedAtMs,
                error: message,
                verified: incomingTransfer.verified
            )
        }
        snapshot.feedbackLevel = "error"
        snapshot.feedbackTitle = "接收失败"
        snapshot.feedbackMessage = message
        snapshot.feedbackHint = "如果重新收到相同文件清单，当前会话内仍可尝试续传。"
        snapshot.lastError = message
        runtimeStore.clearIncomingTransfer()
    }

    private func resolveLatestReceivedArtifact() throws -> ReceivedFileArtifact {
        if let latestReceivedArtifact {
            return latestReceivedArtifact
        }
        guard let summary = snapshot.latestReceivedFile else {
            throw CocoaError(.fileNoSuchFile)
        }
        let cachedURL = URL(fileURLWithPath: summary.cachedPath)
        guard FileManager.default.fileExists(atPath: cachedURL.path) else {
            throw CocoaError(.fileNoSuchFile)
        }
        let data = try Data(contentsOf: cachedURL)
        let artifact = ReceivedFileArtifact(summary: summary, data: data)
        latestReceivedArtifact = artifact
        return artifact
    }

    private func restorePersistedRuntimeState() {
        transferHistory = runtimeStore.loadTransferHistory()
        snapshot.transferHistoryCount = transferHistory.count
        snapshot.latestReceivedFile = runtimeStore.loadLatestReceivedFile()
        pendingOutgoingQueue = runtimeStore.loadOutgoingQueue()
        refreshOutgoingQueueSnapshot()
        if let latest = snapshot.latestReceivedFile {
            addLog("已恢复最近接收文件缓存记录：\(latest.relativePath)")
        }
        if !pendingOutgoingQueue.isEmpty {
            addLog("已恢复 \(pendingOutgoingQueue.count) 项待发送队列，重新连通后会自动继续发送")
        }
    }

    private func persistOutgoingQueueState() {
        var descriptors: [OutgoingTransferDescriptor] = []
        if let activeOutgoingDescriptor {
            descriptors.append(activeOutgoingDescriptor)
        }
        descriptors.append(contentsOf: pendingOutgoingQueue)
        runtimeStore.persistOutgoingQueue(descriptors)
    }

    private func persistTransferHistoryState() {
        runtimeStore.persistTransferHistory(Array(transferHistory.suffix(20).reversed()))
    }

    private func addLog(_ message: String) {
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm:ss"
        logs.append("[\(formatter.string(from: Date()))] \(message)")
        if logs.count > 24 {
            logs.removeFirst(logs.count - 24)
        }
    }

    private func handleControllerError(_ error: Error) {
        let message = error.localizedDescription
        snapshot.lastError = message
        snapshot.feedbackLevel = "error"
        snapshot.feedbackTitle = "房间控制器执行失败"
        snapshot.feedbackMessage = message
        snapshot.feedbackHint = "请保留当前日志，稍后继续检查信令、房间、WebRTC 和文件传输状态。"
        addLog("房间控制器错误：\(message)")
    }
}

extension RoomController: SignalingClientListener {
    nonisolated func signalingClientDidOpen() {
        Task { @MainActor in
            self.snapshot.signalingConnected = true
            self.addLog("信令已连接")
        }
    }

    nonisolated func signalingClientDidClose(code: Int, reason: String) {
        Task { @MainActor in
            self.snapshot.signalingConnected = false
            self.addLog(reason.isEmpty ? "信令已断开" : "信令已断开：\(reason)")
        }
    }

    nonisolated func signalingClientDidReceive(event: SignalServerEvent) {
        Task { @MainActor in
            switch event {
            case .roomCreated(let payload):
                self.handleRoomCreated(payload)
            case .roomJoined(let payload):
                self.handleRoomJoined(payload)
            case .peerJoined(let payload):
                self.snapshot.peerClientID = payload.peerClientID
                self.addLog("有设备加入房间 \(payload.roomID)")
                await self.createRemoteOffer()
            case .offer(let payload):
                self.addLog("已收到对端 Offer")
                await self.acceptRemoteOffer(payload)
            case .answer(let payload):
                self.addLog("已收到对端 Answer")
                try? self.session?.acceptAnswer(payload)
                self.refreshConnectionDiagnostics()
            case .iceCandidate:
                self.addLog("当前 iOS 客户端仍使用非 trickle ICE 模式，已忽略 ice_candidate 消息")
            case .peerLeft(let payload):
                self.addLog("对端已离开房间 \(payload.roomID)")
                self.resetSession()
                self.snapshot.feedbackLevel = "warning"
                self.snapshot.feedbackTitle = "对端已离开"
                self.snapshot.feedbackMessage = "对端设备已离开房间 \(payload.roomID)。"
                self.snapshot.feedbackHint = "重新创建房间或再次加入后，可以重新建立直连。"
            case .pong(let status):
                self.addLog("信令心跳已确认：\(status)")
            case .error(let payload):
                self.snapshot.lastError = payload.message
                self.snapshot.feedbackLevel = "error"
                self.snapshot.feedbackTitle = "公网信令协商失败"
                self.snapshot.feedbackMessage = payload.message
                self.snapshot.feedbackHint = "如果两台设备在同一 WiFi，可后续改走局域网模式；跨网则先修复房间或信令状态。"
                self.addLog("服务端错误：\(payload.message)")
            case .unknown(let type):
                self.addLog("已忽略未识别的信令消息：\(type)")
            }
        }
    }

    nonisolated func signalingClientDidFail(message: String, error: Error?) {
        Task { @MainActor in
            self.snapshot.signalingConnected = false
            self.snapshot.lastError = message
            self.snapshot.feedbackLevel = "error"
            self.snapshot.feedbackTitle = "信令连接失败"
            self.snapshot.feedbackMessage = message
            self.snapshot.feedbackHint = "先检查信令地址、端口和网络，再重试创建或加入房间。"
            self.addLog("信令失败：\(message)")
        }
    }
}

extension RoomController: LanDiscoveryServiceListener {
    nonisolated func lanDiscoveryServiceDidUpdatePeers(_ peers: [LanDiscoveredPeer]) {
        Task { @MainActor in
            self.snapshot.nearbyPeers = peers
        }
    }

    nonisolated func lanDiscoveryServiceDidFail(message: String) {
        Task { @MainActor in
            self.addLog(message)
        }
    }
}

extension RoomController: WebRTCSessionListener {
    nonisolated func webRTCSessionDidChangeConnectionState(_ state: String) {
        Task { @MainActor in
            self.snapshot.connectionState = state.lowercased()
            self.refreshConnectionDiagnostics()
        }
    }

    nonisolated func webRTCSessionDidChangeIceState(_ state: String) {
        Task { @MainActor in
            self.snapshot.iceState = state.lowercased()
            self.refreshConnectionDiagnostics()
        }
    }

    nonisolated func webRTCSessionDidOpenChannel() {
        Task { @MainActor in
            self.snapshot.channelReady = true
            self.snapshot.feedbackLevel = "info"
            self.snapshot.feedbackTitle = "数据通道已打开"
            self.snapshot.feedbackMessage = "WebRTC DataChannel 已打开，正在完成端到端加密握手。"
            self.snapshot.feedbackHint = "双方交换 Hello 并派生 AES-GCM 会话密钥后，就能直接开始文件收发。"
            self.addLog("数据通道已打开")
            self.sendSecureHello()
            self.refreshConnectionDiagnostics()
        }
    }

    nonisolated func webRTCSessionDidCloseChannel() {
        Task { @MainActor in
            self.snapshot.channelReady = false
            self.snapshot.secureChannelReady = false
            self.snapshot.feedbackLevel = "warning"
            self.snapshot.feedbackTitle = "数据通道已关闭"
            self.snapshot.feedbackMessage = "当前 WebRTC 数据通道已经关闭，需要重新创建或加入房间。"
            self.snapshot.feedbackHint = "如果刚才已经建立直连，优先检查对端是否离开了房间。"
            self.addLog("数据通道已关闭")
        }
    }

    nonisolated func webRTCSessionDidReceiveJSON(_ message: String) {
        Task { @MainActor in
            self.handlePeerControlMessage(message)
        }
    }

    nonisolated func webRTCSessionDidReceiveBinary(_ data: Data) {
        Task { @MainActor in
            self.handleIncomingBinaryChunk(data)
        }
    }

    nonisolated func webRTCSessionDidFail(message: String) {
        Task { @MainActor in
            self.addLog("WebRTC 错误：\(message)")
            self.snapshot.lastError = message
        }
    }
}
