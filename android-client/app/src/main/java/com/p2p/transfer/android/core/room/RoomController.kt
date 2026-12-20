package com.p2p.transfer.android.core.room

import android.content.Context
import com.p2p.transfer.android.core.crypto.SecureChannel
import com.p2p.transfer.android.core.diagnostics.ConnectionDiagnosticsSnapshot
import com.p2p.transfer.android.core.diagnostics.SignalProbeSnapshot
import com.p2p.transfer.android.core.lan.LanDiscoveredPeer
import com.p2p.transfer.android.core.lan.LanDiscoveryService
import com.p2p.transfer.android.core.lan.LanOfferRequest
import com.p2p.transfer.android.core.lan.LanReceiverState
import com.p2p.transfer.android.core.lan.LanSignalServer
import com.p2p.transfer.android.core.pairing.PairingInviteResolver
import com.p2p.transfer.android.core.protocol.CreateRoomPayload
import com.p2p.transfer.android.core.protocol.ErrorPayload
import com.p2p.transfer.android.core.protocol.FileCompletePayload
import com.p2p.transfer.android.core.protocol.FileErrorPayload
import com.p2p.transfer.android.core.protocol.FileListRequestPayload
import com.p2p.transfer.android.core.protocol.FileListResponsePayload
import com.p2p.transfer.android.core.protocol.FileManifestPayload
import com.p2p.transfer.android.core.protocol.FilePullRequestPayload
import com.p2p.transfer.android.core.protocol.FilePullResponsePayload
import com.p2p.transfer.android.core.protocol.FileResumeAckPayload
import com.p2p.transfer.android.core.protocol.FileResumeRequestPayload
import com.p2p.transfer.android.core.protocol.HelloPayload
import com.p2p.transfer.android.core.protocol.IceServer
import com.p2p.transfer.android.core.protocol.LanPairingSession
import com.p2p.transfer.android.core.protocol.P2PProtocol
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import com.p2p.transfer.android.core.protocol.RoomCreatedPayload
import com.p2p.transfer.android.core.protocol.RoomJoinedPayload
import com.p2p.transfer.android.core.protocol.SessionDescriptionPayload
import com.p2p.transfer.android.core.protocol.SignalServerEvent
import com.p2p.transfer.android.core.protocol.TransferControlJsonCodec
import com.p2p.transfer.android.core.protocol.TransferControlMessage
import com.p2p.transfer.android.core.signaling.SignalingClient
import com.p2p.transfer.android.core.transfer.IncomingTransferState
import com.p2p.transfer.android.core.transfer.OutgoingQueueItemSnapshot
import com.p2p.transfer.android.core.transfer.OutgoingTransferDescriptor
import com.p2p.transfer.android.core.transfer.ReceivedFileArtifact
import com.p2p.transfer.android.core.transfer.ReceivedFileSummary
import com.p2p.transfer.android.core.transfer.RemoteDirectoryEntrySnapshot
import com.p2p.transfer.android.core.transfer.TransferHistoryEntry
import com.p2p.transfer.android.core.transfer.TransferManifest
import com.p2p.transfer.android.core.transfer.TransferProgressSnapshot
import com.p2p.transfer.android.core.transfer.TransferRuntimeStore
import com.p2p.transfer.android.core.transfer.TransferUtils
import com.p2p.transfer.android.core.webrtc.WebRtcSession
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import org.json.JSONObject

private const val RESUME_NEGOTIATION_TIMEOUT_MS = 10_000L
private const val TRANSFER_SEND_WINDOW_HIGH_WATERMARK = 512 * 1024L
private const val TRANSFER_SEND_WINDOW_LOW_WATERMARK = 128 * 1024L
private const val TRANSFER_SEND_YIELD_CHUNK_INTERVAL = 8

data class RoomConnectionSnapshot(
  val signalUrl: String = "",
  val deviceName: String = "",
  val localClientId: String = "",
  val peerClientId: String = "",
  val activeRoomCode: String = "",
  val activeRoomSignalUrl: String = "",
  val activeRoomExpiresAt: Long = 0,
  val signalingConnected: Boolean = false,
  val connectionType: String = "idle",
  val connectionState: String = "idle",
  val iceState: String = "new",
  val channelReady: Boolean = false,
  val secureChannelReady: Boolean = false,
  val secureChannelAlgorithm: String = SecureChannel.ALGORITHM,
  val currentIceServers: List<IceServer> = emptyList(),
  val connectionDiagnostics: ConnectionDiagnosticsSnapshot = ConnectionDiagnosticsSnapshot(),
  val signalProbe: SignalProbeSnapshot = SignalProbeSnapshot(),
  val lanReceiverState: LanReceiverState = LanReceiverState(),
  val nearbyPeers: List<LanDiscoveredPeer> = emptyList(),
  val remoteDirectoryPath: String = "",
  val remoteDirectoryShareName: String = "",
  val remoteDirectoryEntries: List<RemoteDirectoryEntrySnapshot> = emptyList(),
  val remoteDirectoryLoading: Boolean = false,
  val remoteDirectoryError: String = "",
  val remoteDirectoryLastUpdatedAt: Long = 0,
  val remotePullStatus: String = "",
  val outgoingQueue: List<OutgoingQueueItemSnapshot> = emptyList(),
  val outgoingTransfer: TransferProgressSnapshot? = null,
  val incomingTransfer: TransferProgressSnapshot? = null,
  val latestReceivedFile: ReceivedFileSummary? = null,
  val transferHistoryCount: Int = 0,
  val feedbackLevel: String = "neutral",
  val feedbackTitle: String = "准备就绪",
  val feedbackMessage: String = "先填写信令地址，再创建房间或加入房间。",
  val feedbackHint: String = "同 WiFi 可走局域网本地模式；跨网走信令 + STUN 公网直连。",
  val lastError: String = "",
)

private data class PendingOutgoingResume(
  val descriptor: OutgoingTransferDescriptor,
  val fingerprint: String,
  var timeoutFuture: ScheduledFuture<*>? = null,
)

class RoomController(
  context: Context,
  private val listener: Listener,
) {
  interface Listener {
    fun onStateChanged(snapshot: RoomConnectionSnapshot)
    fun onLog(message: String)
  }

  private val appContext = context.applicationContext
  private val executor: ExecutorService = Executors.newSingleThreadExecutor()
  private val transferExecutor: ExecutorService = Executors.newSingleThreadExecutor()
  private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
  private val secureChannel = SecureChannel()
  private val transferHistory = mutableListOf<TransferHistoryEntry>()
  private val pendingOutgoingQueue = mutableListOf<OutgoingTransferDescriptor>()
  private val runtimeStore = TransferRuntimeStore(appContext)
  private val lanPeerId = UUID.randomUUID().toString()
  private val lanDiscoveryService = LanDiscoveryService(
    context = appContext,
    peerId = lanPeerId,
    listener = object : LanDiscoveryService.Listener {
      override fun onPeersUpdated(peers: List<LanDiscoveredPeer>) {
        runSerial {
          updateSnapshot {
            copy(nearbyPeers = peers)
          }
        }
      }

      override fun onError(message: String, throwable: Throwable?) {
        runSerial {
          addLog("$message${throwable?.message?.let { "：$it" } ?: ""}")
        }
      }
    },
  )
  private val lanSignalServer = LanSignalServer(
    handler = object : LanSignalServer.Handler {
      override fun onOfferRequest(request: LanOfferRequest): SessionDescriptionPayload {
        return runSerialBlocking {
          refreshLanReceiverSession(reason = "accepted")
          handleIncomingLanOffer(request)
        }
      }
    },
  )

  @Volatile
  private var signalingClient: SignalingClient? = null

  @Volatile
  private var session: WebRtcSession? = null

  @Volatile
  private var snapshot = RoomConnectionSnapshot(
    deviceName = "Android ${android.os.Build.MODEL.orEmpty().ifBlank { UUID.randomUUID().toString().take(8) }}"
  )

  @Volatile
  private var activeOutgoingDescriptor: OutgoingTransferDescriptor? = null

  @Volatile
  private var activeIncomingState: IncomingTransferState? = null

  @Volatile
  private var latestReceivedArtifact: ReceivedFileArtifact? = null

  @Volatile
  private var pendingOutgoingResume: PendingOutgoingResume? = null

  @Volatile
  private var lanReceiverSession: LanPairingSession? = null

  @Volatile
  private var lanReceiverRefreshFuture: ScheduledFuture<*>? = null

  @Volatile
  private var pendingRemoteDirectoryRequestId: String = ""

  @Volatile
  private var pendingRemotePullRequestId: String = ""

  fun currentSnapshot(): RoomConnectionSnapshot = snapshot

  fun hasLatestReceivedFile(): Boolean = snapshot.latestReceivedFile != null

  fun latestReceivedFileName(): String = snapshot.latestReceivedFile?.name.orEmpty()

  fun requestRemoteDirectory(directoryPath: String = "") {
    runSerial {
      try {
        ensureTransferReady()
        val requestId = UUID.randomUUID().toString()
        val normalizedDirectoryPath = ProtocolFormats.normalizeTransferRelativePath(directoryPath, "")
        pendingRemoteDirectoryRequestId = requestId
        updateSnapshot {
          copy(
            remoteDirectoryLoading = true,
            remoteDirectoryError = "",
            remotePullStatus = "",
          )
        }
        requireNotNull(session).sendJson(
          TransferControlJsonCodec.encodeFileListRequestPayload(
            FileListRequestPayload(
              requestId = requestId,
              directoryPath = normalizedDirectoryPath,
            )
          )
        )
        addLog("已请求远端目录：${normalizedDirectoryPath.ifBlank { "/" }}")
      } catch (error: Exception) {
        pendingRemoteDirectoryRequestId = ""
        updateSnapshot {
          copy(
            remoteDirectoryLoading = false,
            remoteDirectoryError = error.message ?: "请求远端目录失败",
          )
        }
        throw error
      }
    }
  }

  fun requestRemoteFile(relativePath: String) {
    runSerial {
      ensureTransferReady()
      val requestId = UUID.randomUUID().toString()
      val normalizedRelativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, "")
      pendingRemotePullRequestId = requestId
      updateSnapshot {
        copy(remotePullStatus = "已请求远端发送 ${normalizedRelativePath.ifBlank { "目标文件" }}")
      }
      requireNotNull(session).sendJson(
        TransferControlJsonCodec.encodeFilePullRequestPayload(
          FilePullRequestPayload(
            requestId = requestId,
            relativePath = normalizedRelativePath,
          )
        )
      )
      addLog("已请求远端发送：${normalizedRelativePath.ifBlank { "目标文件" }}")
    }
  }

  fun updateSignalProbe(signalProbe: SignalProbeSnapshot) {
    runSerial {
      updateSnapshot {
        copy(signalProbe = signalProbe)
      }
    }
  }

  fun restorePersistedRuntimeState() {
    runSerial {
      restorePersistedRuntimeStateInternal()
    }
  }

  fun createRoom(signalUrl: String, deviceName: String) {
    runSerial {
      val normalizedSignalUrl = ProtocolFormats.normalizeSignalUrl(signalUrl)
      require(normalizedSignalUrl.isNotBlank()) { "signalUrl is required" }

      updateSnapshot {
        copy(
          signalUrl = normalizedSignalUrl,
          deviceName = deviceName.ifBlank { snapshot.deviceName },
          connectionType = "p2p",
          feedbackLevel = "info",
          feedbackTitle = "正在连接信令",
          feedbackMessage = "正在连接 $normalizedSignalUrl 并申请创建新房间。",
          feedbackHint = "创建成功后会返回 6 位房间号和当前 ICE 配置。",
          lastError = "",
        )
      }

      ensureSignalingClient(normalizedSignalUrl).createRoom(
        CreateRoomPayload(deviceName = currentSnapshot().deviceName)
      )
      addLog("已向信令服务发送创建房间请求")
    }
  }

  fun joinRoom(rawInput: String, currentSignalUrl: String, deviceName: String) {
    runSerial {
      val resolved = PairingInviteResolver.resolve(rawValue = rawInput, currentSignalUrl = currentSignalUrl)
      require(ProtocolFormats.isValidRoomCode(resolved.roomId)) { "请输入有效的 6 位房间号或邀请串" }
      require(resolved.signalUrl.isNotBlank()) { "invite payload signal url is missing" }

      updateSnapshot {
        copy(
          signalUrl = resolved.signalUrl,
          deviceName = deviceName.ifBlank { snapshot.deviceName },
          connectionType = "p2p",
          feedbackLevel = "info",
          feedbackTitle = "正在加入房间",
          feedbackMessage = "正在连接 ${resolved.signalUrl} 并加入房间 ${resolved.roomId}。",
          feedbackHint = "如果当前是邀请串导入，加入前会自动切换到邀请串里的信令地址。",
          lastError = "",
        )
      }

      ensureSignalingClient(resolved.signalUrl).joinRoom(resolved.roomId)
      addLog("已发送加入房间请求：${resolved.roomId}")
    }
  }

  fun sendPing() {
    runSerial {
      requireNotNull(signalingClient) { "当前还没有可用的信令连接" }.sendPing()
      addLog("已发送信令心跳")
    }
  }

  fun startLanReceiver(deviceName: String) {
    runSerial {
      val signalPort = lanSignalServer.start()
      refreshLanReceiverSession(deviceName = deviceName.ifBlank { currentSnapshot().deviceName }, signalPort = signalPort, reason = "manual")
      addLog("局域网接收器已就绪，监听端口 $signalPort")
    }
  }

  fun stopLanReceiver() {
    runSerial {
      lanReceiverRefreshFuture?.cancel(false)
      lanReceiverRefreshFuture = null
      lanReceiverSession = null
      lanDiscoveryService.stop()
      lanSignalServer.stop()
      updateSnapshot {
        copy(
          lanReceiverState = LanReceiverState(),
          nearbyPeers = emptyList(),
        )
      }
      addLog("局域网接收器已停止")
    }
  }

  fun refreshLanPeers() {
    runSerial {
      updateSnapshot {
        copy(nearbyPeers = lanDiscoveryService.listPeers())
      }
      addLog("附近设备已刷新：${currentSnapshot().nearbyPeers.size} 台")
    }
  }

  fun connectLanPeer(peer: LanDiscoveredPeer) {
    runSerial {
      require(peer.pairingToken.isNotBlank() && peer.pairingCode.isNotBlank()) { "附近设备缺少局域网配对信息，请等待列表刷新后再试" }
      require(!ProtocolFormats.isLanPairingSessionExpired(peer.expiresAt)) { "附近设备的局域网配对信息已过期，请等待其自动刷新后重试" }

      try {
        signalingClient?.disconnect()
        signalingClient = null
        clearActiveRemoteRoom()
        val nextSession = WebRtcSession(
          context = appContext,
          iceServers = emptyList(),
          lanOnly = true,
        )
        bindSession(nextSession, "lan")
        updateSnapshot {
          copy(
            feedbackLevel = "info",
            feedbackTitle = "正在发起局域网直连",
            feedbackMessage = "正在通过同 WiFi 局域网直连 ${peer.deviceName}...",
            feedbackHint = "当前路径不会经过公网服务端信令，只走本地握手和 host candidate。",
          )
        }

        val offer = nextSession.createOffer()
        val requestId = UUID.randomUUID().toString()
        val response = postLanOffer(peer = peer, requestId = requestId, offer = offer)
        addLog("已收到 ${peer.deviceName} 的本地应答，正在等待数据通道打开")
        nextSession.acceptAnswer(response)
        nextSession.waitForChannelOpen(P2PProtocol.LAN_SIGNAL_TIMEOUT_MS)
        addLog("${peer.deviceName} 已接受局域网直连请求")
      } catch (error: Exception) {
        handleConnectionFailure(error.message ?: "局域网直连失败")
      }
    }
  }

  fun sendFile(
    name: String,
    mimeType: String,
    buffer: ByteArray,
    relativePath: String? = null,
    sourceUri: String? = null,
  ) {
    runSerial {
      ensureTransferReady()

      val descriptor = TransferUtils.createOutgoingTransfer(
        name = name,
        buffer = buffer,
        relativePath = relativePath ?: name,
        mimeType = mimeType,
        sourceUri = sourceUri.orEmpty(),
      )
      enqueueOutgoingDescriptor(descriptor)
    }
  }

  private fun enqueueOutgoingDescriptor(descriptor: OutgoingTransferDescriptor) {
    if (activeOutgoingDescriptor == null) {
      startOutgoingNegotiation(descriptor)
      return
    }

    pendingOutgoingQueue += descriptor
    refreshOutgoingQueueSnapshot()
    persistOutgoingQueueState()
    addLog("已加入发送队列：${formatTransferLabel(descriptor.relativePath, descriptor.name)}")
    updateSnapshot {
      copy(
        feedbackLevel = "info",
        feedbackTitle = "文件已加入队列",
        feedbackMessage = "当前仍有文件在发送，新的文件会排队串行继续发送。",
        feedbackHint = "待发送队列中的文件会在上一项完成后自动继续。",
        lastError = "",
      )
    }
  }

  private fun startOutgoingNegotiation(descriptor: OutgoingTransferDescriptor) {
    activeOutgoingDescriptor = descriptor
    persistOutgoingQueueState()

    val progress = createTransferProgressSnapshot(
      transferId = descriptor.id,
      name = descriptor.name,
      relativePath = descriptor.relativePath,
      size = descriptor.size,
      mimeType = descriptor.mimeType,
      direction = "outgoing",
      status = "negotiating",
      transferredBytes = 0,
      currentChunk = 0,
      totalChunks = descriptor.totalChunks,
      sha256 = descriptor.sha256,
      statusDetail = "正在等待接收端返回续传状态",
    )

    updateSnapshot {
      copy(
        outgoingTransfer = progress,
        feedbackLevel = "info",
        feedbackTitle = if (outgoingQueue.isEmpty()) "发送准备完成" else "队列正在发送下一项",
        feedbackMessage = "已生成文件清单，正在等待接收端确认续传起点。",
        feedbackHint = if (outgoingQueue.isEmpty()) {
          "如果对端没有历史分片，会从头开始接收当前文件。"
        } else {
          "当前文件发送完成后，后续排队文件会继续自动发送。"
        },
        lastError = "",
      )
    }

    try {
      requireNotNull(session).sendJson(
        TransferControlJsonCodec.encodeManifestPayload(createManifestPayload(descriptor))
      )
      armOutgoingResumeTimeout(descriptor)
      addLog("已发送文件清单：${formatTransferLabel(descriptor.relativePath, descriptor.name)}")
    } catch (error: Exception) {
      markTransferFailed(error.message ?: "发送文件清单失败", direction = "outgoing", notifyPeer = false)
    }
  }

  private fun startNextQueuedOutgoingIfPossible() {
    if (activeOutgoingDescriptor != null) {
      return
    }

    if (!snapshot.channelReady || !snapshot.secureChannelReady || session == null) {
      return
    }

    val nextDescriptor = pendingOutgoingQueue.removeFirstOrNull() ?: run {
      refreshOutgoingQueueSnapshot()
      return
    }
    refreshOutgoingQueueSnapshot()
    startOutgoingNegotiation(nextDescriptor)
  }

  private fun refreshOutgoingQueueSnapshot() {
    updateSnapshot {
      copy(
        outgoingQueue = pendingOutgoingQueue.map { descriptor ->
          OutgoingQueueItemSnapshot(
            id = descriptor.id,
            name = descriptor.name,
            relativePath = descriptor.relativePath,
            size = descriptor.size,
            mimeType = descriptor.mimeType,
          )
        }
      )
    }
  }

  fun writeLatestReceivedFile(outputStream: OutputStream): String {
    val artifact = resolveLatestReceivedArtifact()
    outputStream.use { stream ->
      stream.write(artifact.buffer)
      stream.flush()
    }
    return artifact.summary.name
  }

  fun disconnect() {
    runSerial {
      disconnectInternal(
        updateFeedback = true,
        reason = "已主动断开当前房间与信令连接",
      )
    }
  }

  fun release() {
    lanReceiverRefreshFuture?.cancel(false)
    lanReceiverRefreshFuture = null
    lanReceiverSession = null
    lanDiscoveryService.release()
    lanSignalServer.release()
    disconnectInternal(
      updateFeedback = false,
      reason = "",
    )
    transferExecutor.shutdownNow()
    scheduler.shutdownNow()
    executor.shutdownNow()
  }

  private fun ensureSignalingClient(signalUrl: String): SignalingClient {
    val existing = signalingClient
    if (existing != null && existing.isConnected() && existing.url() == signalUrl) {
      return existing
    }

    if (existing != null) {
      existing.disconnect()
      signalingClient = null
    }

    val nextClient = SignalingClient(
      listener = object : SignalingClient.Listener {
        override fun onOpen() {
          runSerial {
            updateSnapshot {
              copy(
                signalingConnected = true,
                signalUrl = signalUrl,
              )
            }
            addLog("信令已连接")
          }
        }

        override fun onClosed(code: Int, reason: String) {
          runSerial {
            updateSnapshot {
              copy(signalingConnected = false)
            }
            if (reason.isNotBlank()) {
              addLog("信令已断开：$reason")
            } else {
              addLog("信令已断开")
            }
          }
        }

        override fun onEvent(event: SignalServerEvent) {
          runSerial {
            handleSignalEvent(event)
          }
        }

        override fun onFailure(message: String, throwable: Throwable?) {
          runSerial {
            updateSnapshot {
              copy(
                signalingConnected = false,
                lastError = message,
                feedbackLevel = "error",
                feedbackTitle = "信令连接失败",
                feedbackMessage = message,
                feedbackHint = "先检查信令地址、端口和网络，再重试创建或加入房间。",
              )
            }
            addLog("信令失败：$message")
          }
        }
      }
    )

    nextClient.connect(signalUrl)
    signalingClient = nextClient
    return nextClient
  }

  private fun handleSignalEvent(event: SignalServerEvent) {
    when (event) {
      is SignalServerEvent.RoomCreated -> handleRoomCreated(event.payload)
      is SignalServerEvent.RoomJoined -> handleRoomJoined(event.payload)
      is SignalServerEvent.PeerJoined -> {
        updateSnapshot {
          copy(peerClientId = event.payload.peerClientId)
        }
        addLog("有设备加入房间 ${event.payload.roomId}")
        createRemoteOffer()
      }
      is SignalServerEvent.Offer -> {
        addLog("已收到对端 Offer")
        acceptRemoteOffer(event.payload)
      }
      is SignalServerEvent.Answer -> {
        addLog("已收到对端 Answer")
        session?.acceptAnswer(event.payload)
        refreshConnectionDiagnostics()
      }
      is SignalServerEvent.IceCandidate -> {
        addLog("当前 Android 客户端仍使用非 trickle ICE 模式，已忽略 ice_candidate 消息")
      }
      is SignalServerEvent.PeerLeft -> {
        addLog("对端已离开房间 ${event.payload.roomId}")
        if (event.payload.roomClosed) {
          clearActiveRemoteRoom()
        }
        resetSession()
        updateSnapshot {
          copy(
            feedbackLevel = "warning",
            feedbackTitle = "对端已离开",
            feedbackMessage = "对端设备已离开房间 ${event.payload.roomId}。",
            feedbackHint = "重新创建房间或再次加入后，可以重新建立直连。",
          )
        }
      }
      is SignalServerEvent.Pong -> {
        addLog("信令心跳已确认：${event.status}")
      }
      is SignalServerEvent.Error -> {
        handleSignalError(event.payload)
      }
      is SignalServerEvent.Unknown -> {
        addLog("已忽略未识别的信令消息：${event.type}")
      }
    }
  }

  private fun handleRoomCreated(payload: RoomCreatedPayload) {
    updateSnapshot {
      copy(
        localClientId = payload.clientId,
        activeRoomCode = payload.roomId,
        activeRoomSignalUrl = signalUrl,
        activeRoomExpiresAt = payload.expiresAt,
        currentIceServers = payload.iceServers,
        feedbackLevel = "info",
        feedbackTitle = "房间已就绪",
        feedbackMessage = "房间 ${payload.roomId} 正在等待另一台设备加入。",
        feedbackHint = "让另一台客户端输入房间号或扫码后，会开始公网 P2P 打洞和直连。",
      )
    }
    addLog("房间已创建：${payload.roomId}")
  }

  private fun handleRoomJoined(payload: RoomJoinedPayload) {
    updateSnapshot {
      copy(
        localClientId = payload.clientId,
        activeRoomCode = payload.roomId,
        activeRoomSignalUrl = signalUrl,
        activeRoomExpiresAt = payload.expiresAt,
        currentIceServers = payload.iceServers,
        feedbackLevel = "info",
        feedbackTitle = "已加入房间",
        feedbackMessage = "已加入房间 ${payload.roomId}，正在等待房主发起连接。",
        feedbackHint = "如果长时间没有进入连接阶段，检查对端是否仍在线。",
      )
    }
    addLog("已加入房间：${payload.roomId}")
  }

  private fun handleSignalError(payload: ErrorPayload) {
    if (payload.code in listOf("room_expired", "room_not_found")) {
      clearActiveRemoteRoom()
    }

    updateSnapshot {
      copy(
        lastError = payload.message,
        feedbackLevel = "error",
        feedbackTitle = "公网信令协商失败",
        feedbackMessage = resolveSignalingErrorMessage(payload),
        feedbackHint = "如果两台设备在同一 WiFi，可后续改走局域网模式；跨网则先修复房间或信令状态。",
      )
    }
    addLog("服务端错误：${payload.message}")
  }

  private fun refreshLanReceiverSession(
    deviceName: String = currentSnapshot().deviceName,
    signalPort: Int = requireNotNull(lanSignalServer.currentPort()) { "LAN signaling server is not running" },
    reason: String = "manual",
  ): LanReceiverState {
    val session = ProtocolFormats.createLanPairingSession()
    lanReceiverSession = session
    lanSignalServer.setReceiverSession(session)
    lanDiscoveryService.start(
      deviceName = deviceName,
      signalPort = signalPort,
      pairingToken = session.pairingToken,
      pairingCode = session.pairingCode,
      expiresAt = session.expiresAt,
    )

    val receiverState = LanReceiverState(
      active = true,
      signalPort = signalPort,
      pairingCode = session.pairingCode,
      expiresAt = session.expiresAt,
    )
    lanReceiverRefreshFuture?.cancel(false)
    val delayMs = max(1_000L, session.expiresAt - System.currentTimeMillis())
    lanReceiverRefreshFuture = scheduler.schedule(
      {
        try {
          runSerial {
            refreshLanReceiverSession(deviceName = deviceName, signalPort = signalPort, reason = "expired")
          }
        } catch (error: Exception) {
          addLog("局域网配对口令自动刷新失败：${error.message}")
        }
      },
      delayMs,
      TimeUnit.MILLISECONDS,
    )

    updateSnapshot {
      copy(
        deviceName = deviceName,
        lanReceiverState = receiverState,
        nearbyPeers = lanDiscoveryService.listPeers(),
      )
    }

    if (reason == "accepted") {
      addLog("局域网配对口令已在收到连接请求后自动刷新：${session.pairingCode}")
    }

    return receiverState
  }

  private fun handleIncomingLanOffer(request: LanOfferRequest): SessionDescriptionPayload {
    try {
      signalingClient?.disconnect()
      signalingClient = null
      clearActiveRemoteRoom()
      val nextSession = WebRtcSession(
        context = appContext,
        iceServers = emptyList(),
        lanOnly = true,
      )
      bindSession(nextSession, "lan")
      updateSnapshot {
        copy(
          feedbackLevel = "info",
          feedbackTitle = "正在处理局域网请求",
          feedbackMessage = "收到来自 ${request.offer.fromDeviceName.ifBlank { request.remoteAddress }} 的同 WiFi 连接请求。",
          feedbackHint = "当前路径不会经过公网服务端信令，只走本地握手和 host candidate。",
        )
      }

      val answer = nextSession.acceptOffer(SessionDescriptionPayload(sdp = request.offer.sdp))
      addLog("局域网应答已生成，准备返回给发起方")
      return answer
    } catch (error: Exception) {
      handleConnectionFailure(error.message ?: "处理局域网请求失败")
      throw error
    }
  }

  private fun postLanOffer(
    peer: LanDiscoveredPeer,
    requestId: String,
    offer: SessionDescriptionPayload,
  ): SessionDescriptionPayload {
    val query = "token=${urlEncode(peer.pairingToken)}&code=${urlEncode(peer.pairingCode)}"
    val url = URL("http://${peer.address}:${peer.signalPort}/pair/offer?$query")
    val connection = (url.openConnection() as HttpURLConnection).apply {
      connectTimeout = P2PProtocol.LAN_SIGNAL_TIMEOUT_MS.toInt()
      readTimeout = P2PProtocol.LAN_SIGNAL_TIMEOUT_MS.toInt()
      requestMethod = "POST"
      doInput = true
      doOutput = true
      setRequestProperty("Content-Type", "application/json")
    }

    val payload = JSONObject()
      .put("requestId", requestId)
      .put("type", "offer")
      .put("sdp", offer.sdp)
      .put("fromPeerId", lanPeerId)
      .put("fromDeviceName", currentSnapshot().deviceName)
      .toString()
      .toByteArray(StandardCharsets.UTF_8)

    connection.outputStream.use { stream ->
      stream.write(payload)
      stream.flush()
    }

    return try {
      val responseCode = connection.responseCode
      val responseBody = readText(connection.errorStream ?: connection.inputStream)
      if (responseCode !in 200..299) {
        val message = resolveLanConnectionFailure(peer, responseBody)
        throw IllegalStateException(message)
      }

      val answerPayload = JSONObject(responseBody)
      SessionDescriptionPayload(sdp = answerPayload.optString("sdp").trim())
    } finally {
      connection.disconnect()
    }
  }

  private fun resolveLanConnectionFailure(peer: LanDiscoveredPeer, responseBody: String): String {
    return try {
      val payload = JSONObject(responseBody.ifBlank { "{}" })
      when (payload.optString("error")) {
        "pairing_expired" -> "${peer.deviceName} 的局域网配对口令刚刚过期，请等待其自动刷新后重试。"
        "invalid_pairing_token", "invalid_pairing_code" -> "${peer.deviceName} 的局域网配对信息已刷新，请从附近设备列表重新发起连接。"
        "receiver_busy" -> "${peer.deviceName} 当前正在处理另一条局域网连接，请稍后再试。"
        "receiver_inactive" -> "${peer.deviceName} 当前未开启局域网接收。"
        else -> payload.optString("message").ifBlank { "局域网直连失败" }
      }
    } catch (_: Exception) {
      "局域网直连失败"
    }
  }

  private fun urlEncode(value: String): String {
    return URLEncoder.encode(value, StandardCharsets.UTF_8.name())
  }

  private fun readText(stream: InputStream?): String {
    if (stream == null) {
      return ""
    }
    return stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
  }

  private fun createRemoteOffer() {
    try {
      val nextSession = WebRtcSession(
        context = appContext,
        iceServers = currentSnapshot().currentIceServers,
      )
      bindSession(nextSession, "p2p")
      updateSnapshot {
        copy(
          feedbackLevel = "info",
          feedbackTitle = "正在生成 Offer",
          feedbackMessage = "已有设备加入房间，正在生成 Offer 并等待直连数据通道...",
          feedbackHint = "当前 Android 端会等待 ICE 收集完成后一次性发送 Offer。",
        )
      }

      val offer = nextSession.createOffer()
      requireNotNull(signalingClient) { "signaling client is unavailable" }.sendOffer(offer)
      addLog("Offer 已发送，正在等待对端 Answer")
      nextSession.waitForChannelOpen()
    } catch (error: Exception) {
      handleConnectionFailure(error.message ?: "failed to create remote offer")
    }
  }

  private fun acceptRemoteOffer(payload: SessionDescriptionPayload) {
    try {
      val nextSession = WebRtcSession(
        context = appContext,
        iceServers = currentSnapshot().currentIceServers,
      )
      bindSession(nextSession, "p2p")
      updateSnapshot {
        copy(
          feedbackLevel = "info",
          feedbackTitle = "正在创建 Answer",
          feedbackMessage = "已收到对端 Offer，正在创建 Answer 并协商直连数据通道...",
          feedbackHint = "当前 Android 端会等待 ICE 收集完成后一次性发送 Answer。",
        )
      }

      val answer = nextSession.acceptOffer(payload)
      requireNotNull(signalingClient) { "signaling client is unavailable" }.sendAnswer(answer)
      addLog("Answer 已发送，正在等待数据通道打开")
      nextSession.waitForChannelOpen()
    } catch (error: Exception) {
      handleConnectionFailure(error.message ?: "failed to accept remote offer")
    }
  }

  private fun bindSession(nextSession: WebRtcSession, connectionType: String) {
    resetSession()
    secureChannel.reset()
    session = nextSession
    updateSnapshot {
      copy(
        connectionType = connectionType,
        connectionState = "connecting",
        iceState = "new",
        channelReady = false,
        secureChannelReady = false,
        secureChannelAlgorithm = SecureChannel.ALGORITHM,
        lastError = "",
      )
    }

    nextSession.listener = object : WebRtcSession.Listener {
      override fun onConnectionStateChanged(state: String) {
        runSerial {
          updateSnapshot {
            copy(connectionState = state.lowercase())
          }
          refreshConnectionDiagnostics()
        }
      }

      override fun onIceStateChanged(state: String) {
        runSerial {
          updateSnapshot {
            copy(iceState = state.lowercase())
          }
          refreshConnectionDiagnostics()
        }
      }

      override fun onChannelOpen() {
        runSerial {
          updateSnapshot {
            copy(
              channelReady = true,
              feedbackLevel = "info",
              feedbackTitle = "数据通道已打开",
              feedbackMessage = "WebRTC DataChannel 已打开，正在完成端到端加密握手。",
              feedbackHint = "双方交换 Hello 并派生 AES-GCM 会话密钥后，就能直接开始文件收发。",
            )
          }
          addLog("数据通道已打开")
          sendSecureHello()
          refreshConnectionDiagnostics()
        }
      }

      override fun onChannelClose() {
        runSerial {
          updateSnapshot {
            copy(
              channelReady = false,
              secureChannelReady = false,
              feedbackLevel = "warning",
              feedbackTitle = "数据通道已关闭",
              feedbackMessage = "当前 WebRTC 数据通道已经关闭，需要重新创建或加入房间。",
              feedbackHint = "如果刚才已经建立直连，优先检查对端是否离开了房间。",
            )
          }
          addLog("数据通道已关闭")
        }
      }

      override fun onJsonMessage(message: String) {
        runSerial {
          handlePeerControlMessage(message)
        }
      }

      override fun onBinaryMessage(payload: ByteArray) {
        runSerial {
          handleIncomingBinaryChunk(payload)
        }
      }

      override fun onError(message: String) {
        runSerial {
          addLog("WebRTC 错误：$message")
          updateSnapshot {
            copy(lastError = message)
          }
        }
      }
    }
  }

  private fun sendSecureHello() {
    val currentSession = requireNotNull(session) { "webrtc session is unavailable" }
    val hello = HelloPayload(
      deviceName = currentSnapshot().deviceName,
      sentAt = System.currentTimeMillis(),
      crypto = secureChannel.createHelloPayload(),
    )
    currentSession.sendJson(TransferControlJsonCodec.encodeHelloPayload(hello))
    addLog("已发送端到端加密 Hello")
  }

  private fun handlePeerControlMessage(rawMessage: String) {
    when (val message = TransferControlJsonCodec.decodeMessage(rawMessage)) {
      is TransferControlMessage.Hello -> handleSecureHello(message.payload)
      is TransferControlMessage.FileManifest -> handleIncomingManifest(message.payload)
      is TransferControlMessage.FileResumeRequest -> handleOutgoingResumeRequest(message.payload)
      is TransferControlMessage.FileResumeAck -> handleIncomingResumeAck(message.payload)
      is TransferControlMessage.FileComplete -> finalizeIncomingTransfer(message.payload)
      is TransferControlMessage.FileError -> handlePeerTransferError(message.payload)
      is TransferControlMessage.FileListRequest -> handleRemoteDirectoryRequest(message.payload)
      is TransferControlMessage.FileListResponse -> handleRemoteDirectoryResponse(message.payload)
      is TransferControlMessage.FilePullRequest -> handleRemoteFilePullRequest(message.payload)
      is TransferControlMessage.FilePullResponse -> handleRemoteFilePullResponse(message.payload)
      is TransferControlMessage.Unknown -> addLog("已忽略未识别的对端控制消息：${message.kind}")
    }
  }

  private fun handleRemoteDirectoryRequest(payload: FileListRequestPayload) {
    respondRemoteDirectoryRequest(
      requestId = payload.requestId,
      directoryPath = payload.directoryPath,
      shareName = "",
      entries = emptyList(),
      error = "当前 Android 端第一阶段还不支持作为共享目录宿主",
    )
  }

  private fun handleRemoteDirectoryResponse(payload: FileListResponsePayload) {
    if (pendingRemoteDirectoryRequestId.isNotBlank() && payload.requestId != pendingRemoteDirectoryRequestId) {
      return
    }

    pendingRemoteDirectoryRequestId = ""
    updateSnapshot {
      copy(
        remoteDirectoryPath = ProtocolFormats.normalizeTransferRelativePath(payload.directoryPath, ""),
        remoteDirectoryShareName = payload.shareName,
        remoteDirectoryEntries = payload.entries.map { entry ->
          RemoteDirectoryEntrySnapshot(
            name = entry.name,
            relativePath = ProtocolFormats.normalizeTransferRelativePath(entry.relativePath, entry.name),
            entryType = entry.entryType,
            size = entry.size,
            mimeType = entry.mimeType,
            modifiedAt = entry.modifiedAt,
          )
        },
        remoteDirectoryLoading = false,
        remoteDirectoryError = payload.error,
        remoteDirectoryLastUpdatedAt = System.currentTimeMillis(),
      )
    }

    if (payload.error.isNotBlank()) {
      addLog("远端目录请求失败：${payload.error}")
      return
    }

    addLog(
      "已收到远端目录 ${ProtocolFormats.normalizeTransferRelativePath(payload.directoryPath, "").ifBlank { "/" }}，共 ${payload.entries.size} 个条目"
    )
  }

  private fun handleRemoteFilePullRequest(payload: FilePullRequestPayload) {
    respondRemoteFilePullRequest(
      requestId = payload.requestId,
      relativePath = payload.relativePath,
      accepted = false,
      message = "当前 Android 端第一阶段还不支持作为共享目录宿主",
    )
  }

  private fun handleRemoteFilePullResponse(payload: FilePullResponsePayload) {
    if (pendingRemotePullRequestId.isNotBlank() && payload.requestId != pendingRemotePullRequestId) {
      return
    }

    pendingRemotePullRequestId = ""
    val statusMessage = payload.message.ifBlank {
      if (payload.accepted) {
        "远端已接受拉取请求"
      } else {
        "远端拒绝了拉取请求"
      }
    }
    updateSnapshot {
      copy(remotePullStatus = statusMessage)
    }
    addLog("远端拉取响应：$statusMessage")
  }

  private fun respondRemoteDirectoryRequest(
    requestId: String,
    directoryPath: String,
    shareName: String,
    entries: List<com.p2p.transfer.android.core.protocol.SharedDirectoryEntryPayload>,
    error: String,
  ) {
    try {
      requireNotNull(session).sendJson(
        TransferControlJsonCodec.encodeFileListResponsePayload(
          FileListResponsePayload(
            requestId = requestId,
            directoryPath = ProtocolFormats.normalizeTransferRelativePath(directoryPath, ""),
            shareName = shareName,
            entries = entries,
            error = error,
          )
        )
      )
    } catch (sendError: Exception) {
      addLog("响应远端目录请求失败：${sendError.message}")
    }
  }

  private fun respondRemoteFilePullRequest(
    requestId: String,
    relativePath: String,
    accepted: Boolean,
    message: String,
  ) {
    try {
      requireNotNull(session).sendJson(
        TransferControlJsonCodec.encodeFilePullResponsePayload(
          FilePullResponsePayload(
            requestId = requestId,
            relativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, ""),
            accepted = accepted,
            message = message,
          )
        )
      )
    } catch (sendError: Exception) {
      addLog("响应远端拉取请求失败：${sendError.message}")
    }
  }

  private fun handleSecureHello(payload: HelloPayload) {
    secureChannel.acceptHelloPayload(payload.crypto)
    addLog("对端握手：${payload.deviceName}")

    if (secureChannel.isReady()) {
      updateSnapshot {
        copy(
          secureChannelReady = true,
          secureChannelAlgorithm = payload.crypto.algorithm,
          feedbackLevel = "success",
          feedbackTitle = "P2P 会话已连通",
          feedbackMessage = "数据通道和端到端加密都已就绪，可以直接发送或接收文件。",
          feedbackHint = "当前 Android 端已完成信令、WebRTC、ECDH+HKDF+AES-GCM 与文件控制协议主链路。",
        )
      }
      refreshConnectionDiagnostics()
      startNextQueuedOutgoingIfPossible()
    }
  }

  private fun handleIncomingManifest(payload: FileManifestPayload) {
    require(currentSnapshot().secureChannelReady) { "端到端加密握手尚未完成，已拒绝接收文件清单" }

    val manifest = TransferManifest(
      transferId = payload.transferId,
      name = payload.name,
      relativePath = payload.relativePath,
      size = payload.size,
      mimeType = payload.mimeType,
      chunkSize = payload.chunkSize,
      totalChunks = payload.totalChunks,
      sha256 = payload.sha256,
    )

    var incoming = activeIncomingState
    var resumeFromChunk = 0
    var receivedBytes = 0L
    val statusDetail: String

    if (TransferUtils.canResumeIncomingTransfer(incoming, manifest)) {
      val previous = requireNotNull(incoming)
      val summary = TransferUtils.summarizeReceivedChunks(previous.receivedChunks, previous.size)
      incoming = TransferUtils.createIncomingTransfer(manifest).apply {
        receivedChunks += previous.receivedChunks
        receivedBytes = previous.receivedBytes
        status = "negotiating"
      }
      activeIncomingState = incoming
      incoming?.let { runtimeStore.persistIncomingTransferSnapshot(it) }
      resumeFromChunk = summary.resumeFromChunk
      receivedBytes = summary.receivedBytes
      statusDetail = if (receivedBytes > 0) {
        "正在协商从 ${TransferUtils.formatBytes(receivedBytes)} 处续传"
      } else {
        "正在协商传输起点"
      }
      addLog("可从 ${TransferUtils.formatBytes(receivedBytes)} 处继续接收：${formatTransferLabel(manifest.relativePath, manifest.name)}")
    } else {
      val restored = runtimeStore.loadIncomingTransfer(manifest)
      if (restored != null) {
        incoming = restored
        activeIncomingState = restored
        val summary = TransferUtils.summarizeReceivedChunks(restored.receivedChunks, restored.size)
        resumeFromChunk = summary.resumeFromChunk
        receivedBytes = summary.receivedBytes
        statusDetail = if (receivedBytes > 0) {
          "检测到重启前进度，正在协商从 ${TransferUtils.formatBytes(receivedBytes)} 处续传"
        } else {
          "正在协商传输起点"
        }
        addLog("已恢复上次中断的接收进度：${formatTransferLabel(manifest.relativePath, manifest.name)}")
      } else {
        runtimeStore.clearIncomingTransfer()
        incoming = TransferUtils.createIncomingTransfer(manifest)
        incoming.status = "negotiating"
        activeIncomingState = incoming
        runtimeStore.persistIncomingTransferSnapshot(incoming)
        statusDetail = "正在协商传输起点"
        addLog("收到文件：${formatTransferLabel(manifest.relativePath, manifest.name)}（${TransferUtils.formatBytes(manifest.size)}）")
      }
    }

    updateSnapshot {
      copy(
        incomingTransfer = createTransferProgressSnapshot(
          transferId = manifest.transferId,
          name = manifest.name,
          relativePath = ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, manifest.name),
          size = manifest.size,
          mimeType = manifest.mimeType,
          direction = "incoming",
          status = "negotiating",
          transferredBytes = receivedBytes,
          currentChunk = resumeFromChunk,
          totalChunks = manifest.totalChunks,
          sha256 = manifest.sha256,
          statusDetail = statusDetail,
          resumeFromChunk = resumeFromChunk,
          resumedBytes = receivedBytes,
        ),
        feedbackLevel = "info",
        feedbackTitle = "收到文件清单",
        feedbackMessage = "已收到 ${manifest.name} 的文件清单，正在协商续传进度。",
        feedbackHint = "确认续传起点后，数据通道会直接接收加密分片。",
        lastError = "",
      )
    }

    requireNotNull(session).sendJson(
      TransferControlJsonCodec.encodeResumeRequestPayload(
        FileResumeRequestPayload(
          transferId = manifest.transferId,
          name = manifest.name,
          relativePath = manifest.relativePath,
          size = manifest.size,
          sha256 = manifest.sha256,
          resumeFromChunk = resumeFromChunk,
          receivedBytes = receivedBytes,
        )
      )
    )
  }

  private fun handleOutgoingResumeRequest(payload: FileResumeRequestPayload) {
    val pending = pendingOutgoingResume
    if (pending == null) {
      addLog("已忽略未预期的续传请求")
      return
    }

    val fingerprint = TransferUtils.buildTransferFingerprint(
      sha256 = payload.sha256,
      size = payload.size,
      relativePath = payload.relativePath,
      name = payload.name,
    )
    if (fingerprint != pending.fingerprint) {
      addLog("已忽略与当前文件不匹配的续传请求")
      return
    }

    startOutgoingTransfer(
      descriptor = pending.descriptor,
      resumeFromChunk = payload.resumeFromChunk,
      receivedBytes = payload.receivedBytes,
    )
  }

  private fun handleIncomingResumeAck(payload: FileResumeAckPayload) {
    val current = activeIncomingState
    if (current == null || current.id != payload.transferId) {
      addLog("已忽略与当前接收任务不匹配的续传确认")
      return
    }

    current.status = "receiving"
    updateSnapshot {
      copy(
        incomingTransfer = updateTransferProgress(
          base = incomingTransfer ?: createTransferProgressSnapshot(
            transferId = current.id,
            name = current.name,
            relativePath = current.relativePath,
            size = current.size,
            mimeType = current.mimeType,
            direction = "incoming",
            status = "receiving",
            transferredBytes = current.receivedBytes,
            currentChunk = payload.resumeFromChunk,
            totalChunks = current.totalChunks,
            sha256 = current.sha256,
            statusDetail = "正在等待分片数据",
            resumeFromChunk = payload.resumeFromChunk,
            resumedBytes = payload.receivedBytes,
          ),
          status = "receiving",
          transferredBytes = max(current.receivedBytes, payload.receivedBytes),
          currentChunk = max(current.receivedChunks.size, payload.resumeFromChunk),
          statusDetail = if (payload.receivedBytes > 0) {
            "已确认从 ${TransferUtils.formatBytes(payload.receivedBytes)} 处继续接收"
          } else {
            "已确认从头开始接收"
          },
          resumeFromChunk = payload.resumeFromChunk,
          resumedBytes = payload.receivedBytes,
        ),
        feedbackLevel = "info",
        feedbackTitle = "续传起点已确认",
        feedbackMessage = "发送端已确认当前接收起点，正在等待文件分片。",
        feedbackHint = "如果已存在部分分片，会直接从上次进度继续。",
      )
    }
  }

  private fun handleIncomingBinaryChunk(payload: ByteArray) {
    val current = activeIncomingState
    if (current == null) {
      addLog("收到二进制分片，但当前没有活跃接收任务")
      return
    }

    try {
      require(currentSnapshot().secureChannelReady) { "端到端加密通道未就绪，无法解密收到的文件分片" }

      val decryptedChunk = secureChannel.decryptChunk(
        buffer = payload,
        transferId = current.id,
        expectedChunkIndex = current.receivedChunks.size + 1,
      )

      current.receivedChunks += decryptedChunk.bytes
      current.receivedBytes = min(current.size, current.receivedBytes + decryptedChunk.bytes.size)
      current.status = "receiving"
      runtimeStore.appendIncomingChunk(current, decryptedChunk.bytes)

      updateSnapshot {
        copy(
          incomingTransfer = updateTransferProgress(
            base = incomingTransfer ?: createTransferProgressSnapshot(
              transferId = current.id,
              name = current.name,
              relativePath = current.relativePath,
              size = current.size,
              mimeType = current.mimeType,
              direction = "incoming",
              status = "receiving",
              transferredBytes = current.receivedBytes,
              currentChunk = decryptedChunk.chunkIndex,
              totalChunks = current.totalChunks,
              sha256 = current.sha256,
            ),
            status = "receiving",
            transferredBytes = current.receivedBytes,
            currentChunk = decryptedChunk.chunkIndex,
            statusDetail = "正在接收分片 ${decryptedChunk.chunkIndex} / ${current.totalChunks}",
          )
        )
      }
    } catch (error: Exception) {
      markTransferFailed(error.message ?: "接收分片失败", direction = "incoming", notifyPeer = false)
      addLog("接收分片失败：${error.message}")
    }
  }

  private fun finalizeIncomingTransfer(payload: FileCompletePayload) {
    val current = activeIncomingState
    if (current == null || current.id != payload.transferId) {
      addLog("收到文件完成通知，但当前没有匹配的接收任务")
      return
    }

    try {
      updateSnapshot {
        copy(
          incomingTransfer = updateTransferProgress(
            base = incomingTransfer ?: createTransferProgressSnapshot(
              transferId = current.id,
              name = current.name,
              relativePath = current.relativePath,
              size = current.size,
              mimeType = current.mimeType,
              direction = "incoming",
              status = "verifying",
              transferredBytes = current.receivedBytes,
              currentChunk = current.receivedChunks.size,
              totalChunks = current.totalChunks,
              sha256 = current.sha256,
            ),
            status = "verifying",
            transferredBytes = current.receivedBytes,
            currentChunk = current.receivedChunks.size,
            statusDetail = "正在校验 SHA-256",
          )
        )
      }

      val mergedBuffer = TransferUtils.mergeChunks(current.receivedChunks, current.size)
      require(mergedBuffer.size.toLong() == current.size) {
        "文件大小不匹配：期望 ${current.size}，实际 ${mergedBuffer.size}"
      }

      val digest = TransferUtils.digestBytes(mergedBuffer)
      require(digest == current.sha256) { "SHA-256 校验失败" }

      val cachedFile = cacheReceivedFile(current, mergedBuffer)
      val completedAtMs = System.currentTimeMillis()
      val summary = ReceivedFileSummary(
        transferId = current.id,
        name = current.name,
        relativePath = current.relativePath,
        size = current.size,
        mimeType = current.mimeType,
        sha256 = digest,
        cachedPath = cachedFile.absolutePath,
        completedAtMs = completedAtMs,
      )
      latestReceivedArtifact = ReceivedFileArtifact(
        summary = summary,
        buffer = mergedBuffer,
      )
      runtimeStore.clearIncomingTransfer()

      current.receivedChunks.clear()
      current.verified = true
      current.status = "completed"

      transferHistory += TransferUtils.createTransferHistoryEntry(
        id = current.id,
        name = current.name,
        relativePath = current.relativePath,
        size = current.size,
        mimeType = current.mimeType,
        direction = "received",
        verified = true,
        sha256 = digest,
        savedPath = cachedFile.absolutePath,
        cachedLocally = true,
        completedAtMs = completedAtMs,
      )
      persistTransferHistoryState()
      runtimeStore.persistLatestReceivedFile(summary)

      updateSnapshot {
        copy(
          incomingTransfer = updateTransferProgress(
            base = incomingTransfer ?: createTransferProgressSnapshot(
              transferId = current.id,
              name = current.name,
              relativePath = current.relativePath,
              size = current.size,
              mimeType = current.mimeType,
              direction = "incoming",
              status = "completed",
              transferredBytes = current.size,
              currentChunk = current.totalChunks,
              totalChunks = current.totalChunks,
              sha256 = current.sha256,
            ),
            status = "completed",
            transferredBytes = current.size,
            currentChunk = current.totalChunks,
            statusDetail = "校验完成，可导出到本地",
            completedAtMs = completedAtMs,
            verified = true,
          ),
          latestReceivedFile = summary,
          transferHistoryCount = transferHistory.size,
          feedbackLevel = "success",
          feedbackTitle = "文件接收完成",
          feedbackMessage = "已完成 ${current.name} 的接收与校验，可直接导出到本地。",
          feedbackHint = "当前文件已经写入应用缓存目录，也可以通过“导出最近接收文件”保存到指定位置。",
        )
      }
      addLog("文件已接收并校验完成：${formatTransferLabel(current.relativePath, current.name)}")
    } catch (error: Exception) {
      markTransferFailed(error.message ?: "文件校验失败", direction = "incoming", notifyPeer = false)
      addLog("文件校验失败：${error.message}")
    }
  }

  private fun handlePeerTransferError(payload: FileErrorPayload) {
    val direction = if (snapshot.outgoingTransfer?.status in listOf("negotiating", "sending")) {
      "outgoing"
    } else {
      "incoming"
    }
    markTransferFailed(payload.message, direction = direction, notifyPeer = false)
    addLog("对端传输报错：${payload.message}")
  }

  private fun armOutgoingResumeTimeout(descriptor: OutgoingTransferDescriptor) {
    clearPendingOutgoingResume()
    val pending = PendingOutgoingResume(
      descriptor = descriptor,
      fingerprint = TransferUtils.buildTransferFingerprint(
        sha256 = descriptor.sha256,
        size = descriptor.size,
        relativePath = descriptor.relativePath,
        name = descriptor.name,
      ),
    )
    pending.timeoutFuture = scheduler.schedule(
      {
        runSerial {
          val current = pendingOutgoingResume ?: return@runSerial
          if (current.descriptor.id != descriptor.id) {
            return@runSerial
          }
          addLog("续传协商超时，按从头发送继续")
          startOutgoingTransfer(
            descriptor = descriptor,
            resumeFromChunk = 0,
            receivedBytes = 0,
          )
        }
      },
      RESUME_NEGOTIATION_TIMEOUT_MS,
      TimeUnit.MILLISECONDS,
    )
    pendingOutgoingResume = pending
  }

  private fun startOutgoingTransfer(
    descriptor: OutgoingTransferDescriptor,
    resumeFromChunk: Int,
    receivedBytes: Long,
  ) {
    clearPendingOutgoingResume()

    val normalizedResumeFromChunk = min(max(0, resumeFromChunk), descriptor.totalChunks)
    val normalizedReceivedBytes = min(
      descriptor.size,
      max(
        0L,
        if (receivedBytes > 0) {
          receivedBytes
        } else {
          normalizedResumeFromChunk.toLong() * descriptor.chunkSize.toLong()
        },
      ),
    )

    requireNotNull(session).sendJson(
      TransferControlJsonCodec.encodeResumeAckPayload(
        FileResumeAckPayload(
          transferId = descriptor.id,
          name = descriptor.name,
          relativePath = descriptor.relativePath,
          size = descriptor.size,
          sha256 = descriptor.sha256,
          resumeFromChunk = normalizedResumeFromChunk,
          receivedBytes = normalizedReceivedBytes,
        )
      )
    )

    updateSnapshot {
      copy(
        outgoingTransfer = updateTransferProgress(
          base = outgoingTransfer ?: createTransferProgressSnapshot(
            transferId = descriptor.id,
            name = descriptor.name,
            relativePath = descriptor.relativePath,
            size = descriptor.size,
            mimeType = descriptor.mimeType,
            direction = "outgoing",
            status = "sending",
            transferredBytes = normalizedReceivedBytes,
            currentChunk = normalizedResumeFromChunk,
            totalChunks = descriptor.totalChunks,
            sha256 = descriptor.sha256,
            resumeFromChunk = normalizedResumeFromChunk,
            resumedBytes = normalizedReceivedBytes,
          ),
          status = "sending",
          transferredBytes = normalizedReceivedBytes,
          currentChunk = normalizedResumeFromChunk,
          statusDetail = if (normalizedReceivedBytes > 0) {
            "从 ${TransferUtils.formatBytes(normalizedReceivedBytes)} 处继续发送"
          } else {
            "从头开始发送"
          },
          resumeFromChunk = normalizedResumeFromChunk,
          resumedBytes = normalizedReceivedBytes,
        ),
        feedbackLevel = "info",
        feedbackTitle = "正在发送文件",
        feedbackMessage = "发送端已确认续传起点，正在通过加密分片发送文件。",
        feedbackHint = "发送过程中会根据 DataChannel 缓冲区自动节流。",
      )
    }

    if (normalizedReceivedBytes > 0) {
      addLog("继续发送 ${formatTransferLabel(descriptor.relativePath, descriptor.name)}，已复用 ${TransferUtils.formatBytes(normalizedReceivedBytes)}")
    } else {
      addLog("从头开始发送 ${formatTransferLabel(descriptor.relativePath, descriptor.name)}")
    }

    transferExecutor.execute {
      try {
        performOutgoingTransfer(
          descriptor = descriptor,
          startOffset = normalizedReceivedBytes.toInt(),
          resumeFromChunk = normalizedResumeFromChunk,
        )
      } catch (error: Exception) {
        runSerial {
          markTransferFailed(error.message ?: "发送文件失败", direction = "outgoing")
        }
      }
    }
  }

  private fun performOutgoingTransfer(
    descriptor: OutgoingTransferDescriptor,
    startOffset: Int,
    resumeFromChunk: Int,
  ) {
    val currentSession = requireNotNull(session) { "data channel session is unavailable" }
    var yieldedChunks = 0
    var offset = startOffset
    var lastChunkIndex = resumeFromChunk

    while (offset < descriptor.buffer.size) {
      val end = min(offset + descriptor.chunkSize, descriptor.buffer.size)
      val chunkIndex = offset / descriptor.chunkSize + 1
      val plainChunk = descriptor.buffer.copyOfRange(offset, end)
      val encryptedChunk = secureChannel.encryptChunk(
        buffer = plainChunk,
        transferId = descriptor.id,
        chunkIndex = chunkIndex,
      )
      currentSession.sendBinary(encryptedChunk)
      lastChunkIndex = chunkIndex

      runSerial {
        updateSnapshot {
          copy(
            outgoingTransfer = updateTransferProgress(
              base = outgoingTransfer ?: createTransferProgressSnapshot(
                transferId = descriptor.id,
                name = descriptor.name,
                relativePath = descriptor.relativePath,
                size = descriptor.size,
                mimeType = descriptor.mimeType,
                direction = "outgoing",
                status = "sending",
                transferredBytes = end.toLong(),
                currentChunk = chunkIndex,
                totalChunks = descriptor.totalChunks,
                sha256 = descriptor.sha256,
              ),
              status = "sending",
              transferredBytes = end.toLong(),
              currentChunk = chunkIndex,
              statusDetail = "正在发送分片 $chunkIndex / ${descriptor.totalChunks}",
            )
          )
        }
      }

      if (currentSession.bufferedAmount() > TRANSFER_SEND_WINDOW_HIGH_WATERMARK) {
        runSerial {
          updateSnapshot {
            copy(
              outgoingTransfer = outgoingTransfer?.copy(
                statusDetail = "发送缓冲区已到 ${TransferUtils.formatBytes(currentSession.bufferedAmount())}，正在等待回落后继续"
              )
            )
          }
        }
        currentSession.waitForBufferedAmountLow(TRANSFER_SEND_WINDOW_LOW_WATERMARK)
      }

      yieldedChunks += 1
      if (yieldedChunks >= TRANSFER_SEND_YIELD_CHUNK_INTERVAL) {
        yieldedChunks = 0
        Thread.sleep(8)
      }

      offset = end
    }

    currentSession.sendJson(
      TransferControlJsonCodec.encodeFileCompletePayload(
        FileCompletePayload(
          transferId = descriptor.id,
          size = descriptor.size,
          sha256 = descriptor.sha256,
        )
      )
    )

    val completedAtMs = System.currentTimeMillis()
    runSerial {
      transferHistory += TransferUtils.createTransferHistoryEntry(
        id = descriptor.id,
        name = descriptor.name,
        relativePath = descriptor.relativePath,
        size = descriptor.size,
        mimeType = descriptor.mimeType,
        direction = "sent",
        verified = true,
        sha256 = descriptor.sha256,
        completedAtMs = completedAtMs,
      )
      persistTransferHistoryState()

      updateSnapshot {
        copy(
          outgoingTransfer = updateTransferProgress(
            base = outgoingTransfer ?: createTransferProgressSnapshot(
              transferId = descriptor.id,
              name = descriptor.name,
              relativePath = descriptor.relativePath,
              size = descriptor.size,
              mimeType = descriptor.mimeType,
              direction = "outgoing",
              status = "completed",
              transferredBytes = descriptor.size,
              currentChunk = descriptor.totalChunks,
              totalChunks = descriptor.totalChunks,
              sha256 = descriptor.sha256,
            ),
            status = "completed",
            transferredBytes = descriptor.size,
            currentChunk = max(lastChunkIndex, descriptor.totalChunks),
            statusDetail = "发送完成",
            completedAtMs = completedAtMs,
            verified = true,
          ),
          transferHistoryCount = transferHistory.size,
          feedbackLevel = "success",
          feedbackTitle = "文件发送完成",
          feedbackMessage = "已完成 ${descriptor.name} 的发送，对端将继续做完整性校验。",
          feedbackHint = "如果对端已完成校验，就可以直接导出到本地。",
        )
      }
      activeOutgoingDescriptor = null
      persistOutgoingQueueState()
      addLog("文件发送完成：${formatTransferLabel(descriptor.relativePath, descriptor.name)}")
      startNextQueuedOutgoingIfPossible()
    }
  }

  private fun refreshConnectionDiagnostics() {
    val diagnostics = session?.getConnectionDiagnosticsSnapshot() ?: ConnectionDiagnosticsSnapshot()
    updateSnapshot {
      copy(connectionDiagnostics = diagnostics)
    }
  }

  private fun clearActiveRemoteRoom() {
    updateSnapshot {
      copy(
        activeRoomCode = "",
        activeRoomSignalUrl = "",
        activeRoomExpiresAt = 0,
        peerClientId = "",
      )
    }
  }

  private fun clearRemoteDirectoryBrowser() {
    pendingRemoteDirectoryRequestId = ""
    pendingRemotePullRequestId = ""
    updateSnapshot {
      copy(
        remoteDirectoryPath = "",
        remoteDirectoryShareName = "",
        remoteDirectoryEntries = emptyList(),
        remoteDirectoryLoading = false,
        remoteDirectoryError = "",
        remoteDirectoryLastUpdatedAt = 0,
        remotePullStatus = "",
      )
    }
  }

  private fun resetSession() {
    clearPendingOutgoingResume()
    session?.close()
    session = null
    secureChannel.reset()

    if (snapshot.outgoingTransfer?.status in listOf("negotiating", "sending")) {
      updateSnapshot {
        copy(
          outgoingTransfer = outgoingTransfer?.copy(
            status = "failed",
            statusDetail = "连接已断开，发送任务已中止",
            error = "connection closed before file transfer completed",
          )
        )
      }
    }

    activeOutgoingDescriptor?.let { interruptedDescriptor ->
      pendingOutgoingQueue.removeAll { queued -> queued.id == interruptedDescriptor.id }
      pendingOutgoingQueue.add(0, interruptedDescriptor)
    }
    activeOutgoingDescriptor = null
    if (pendingOutgoingQueue.isNotEmpty()) {
      refreshOutgoingQueueSnapshot()
    }
    persistOutgoingQueueState()

    updateSnapshot {
      copy(
        connectionState = "idle",
        iceState = "new",
        channelReady = false,
        secureChannelReady = false,
        connectionDiagnostics = ConnectionDiagnosticsSnapshot(),
      )
    }
    clearRemoteDirectoryBrowser()
  }

  private fun disconnectInternal(updateFeedback: Boolean, reason: String) {
    resetSession()
    signalingClient?.disconnect()
    signalingClient = null
    clearActiveRemoteRoom()
    updateSnapshot {
      copy(
        signalUrl = "",
        signalingConnected = false,
        localClientId = "",
        currentIceServers = emptyList(),
        connectionType = "idle",
        lastError = "",
        feedbackLevel = if (updateFeedback) "neutral" else feedbackLevel,
        feedbackTitle = if (updateFeedback) "已断开" else feedbackTitle,
        feedbackMessage = if (updateFeedback) reason else feedbackMessage,
        feedbackHint = if (updateFeedback) "可以重新创建房间，或输入邀请码再次加入。" else feedbackHint,
      )
    }
    if (updateFeedback && reason.isNotBlank()) {
      addLog(reason)
    }
  }

  private fun handleConnectionFailure(message: String) {
    val failedConnectionType = snapshot.connectionType
    resetSession()
    updateSnapshot {
      copy(
        connectionType = "failed",
        lastError = message,
        feedbackLevel = "warning",
        feedbackTitle = if (failedConnectionType == "lan") "局域网直连未成功建立" else "公网直连未成功建立",
        feedbackMessage = message,
        feedbackHint = if (failedConnectionType == "lan") {
          "先检查两台设备是否在同一 WiFi、是否都开启了局域网接收，以及配对码是否刚刚刷新。"
        } else {
          "先检查房间、信令和当前网络环境；如果两台设备在同一 WiFi，可后续优先切换到局域网直连。"
        },
      )
    }
    addLog("连接失败：$message")
  }

  private fun markTransferFailed(message: String, direction: String, notifyPeer: Boolean = true) {
    if (direction == "outgoing") {
      activeOutgoingDescriptor = null
      updateSnapshot {
        copy(
          outgoingTransfer = outgoingTransfer?.copy(
            status = "failed",
            statusDetail = message,
            error = message,
          ),
          feedbackLevel = "error",
          feedbackTitle = "发送失败",
          feedbackMessage = message,
          feedbackHint = "重新连通后可再次选择同一文件发起传输。",
          lastError = message,
        )
      }
      if (notifyPeer) {
        session?.let { currentSession ->
          runCatching {
            currentSession.sendJson(
              TransferControlJsonCodec.encodeFileErrorPayload(FileErrorPayload(message = message))
            )
          }
        }
      }
      persistOutgoingQueueState()
      startNextQueuedOutgoingIfPossible()
      return
    }

    updateSnapshot {
      copy(
        incomingTransfer = incomingTransfer?.copy(
          status = "failed",
          statusDetail = message,
          error = message,
        ),
        feedbackLevel = "error",
        feedbackTitle = "接收失败",
        feedbackMessage = message,
        feedbackHint = "如果重新收到相同文件清单，当前会话内仍可尝试续传。",
        lastError = message,
      )
    }
    runtimeStore.clearIncomingTransfer()
  }

  private fun resolveSignalingErrorMessage(payload: ErrorPayload): String {
    return when (payload.code) {
      "client_already_in_room" -> "当前客户端已经在另一个房间中，请先断开后再重试。"
      "room_not_found" -> "房间不存在，可能已经失效或被关闭。"
      "room_full" -> "当前房间已有两台设备，暂时无法再加入。"
      "room_expired" -> "房间已过期，请重新创建或获取新的房间号。"
      "peer_not_connected" -> "对端当前不在线，暂时无法继续信令协商。"
      else -> payload.message.ifBlank { "公网信令协商失败" }
    }
  }

  private fun ensureTransferReady() {
    require(currentSnapshot().channelReady) { "数据通道尚未就绪" }
    require(currentSnapshot().secureChannelReady) { "端到端加密握手尚未完成" }
    requireNotNull(session) { "当前没有可用的数据通道会话" }
  }

  private fun clearPendingOutgoingResume() {
    pendingOutgoingResume?.timeoutFuture?.cancel(false)
    pendingOutgoingResume = null
  }

  private fun createManifestPayload(descriptor: OutgoingTransferDescriptor): FileManifestPayload {
    return FileManifestPayload(
      transferId = descriptor.id,
      name = descriptor.name,
      relativePath = descriptor.relativePath,
      size = descriptor.size,
      mimeType = descriptor.mimeType,
      chunkSize = descriptor.chunkSize,
      totalChunks = descriptor.totalChunks,
      sha256 = descriptor.sha256,
    )
  }

  private fun createTransferProgressSnapshot(
    transferId: String,
    name: String,
    relativePath: String,
    size: Long,
    mimeType: String,
    direction: String,
    status: String,
    transferredBytes: Long,
    currentChunk: Int,
    totalChunks: Int,
    sha256: String,
    statusDetail: String = "",
    resumeFromChunk: Int = 0,
    resumedBytes: Long = 0,
    startedAtMs: Long = System.currentTimeMillis(),
    completedAtMs: Long = 0,
    verified: Boolean = false,
    error: String = "",
  ): TransferProgressSnapshot {
    val progress = TransferProgressSnapshot(
      transferId = transferId,
      name = name,
      relativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, name),
      size = size,
      mimeType = mimeType.ifBlank { "application/octet-stream" },
      direction = direction,
      status = status,
      transferredBytes = transferredBytes,
      currentChunk = currentChunk,
      totalChunks = totalChunks,
      sha256 = sha256,
      statusDetail = statusDetail,
      resumeFromChunk = resumeFromChunk,
      resumedBytes = resumedBytes,
      startedAtMs = startedAtMs,
      completedAtMs = completedAtMs,
      verified = verified,
      error = error,
    )
    return updateTransferProgress(
      base = progress,
      status = status,
      transferredBytes = transferredBytes,
      currentChunk = currentChunk,
      statusDetail = statusDetail,
      resumeFromChunk = resumeFromChunk,
      resumedBytes = resumedBytes,
      completedAtMs = completedAtMs,
      verified = verified,
      error = error,
    )
  }

  private fun updateTransferProgress(
    base: TransferProgressSnapshot,
    status: String,
    transferredBytes: Long,
    currentChunk: Int,
    statusDetail: String,
    resumeFromChunk: Int = base.resumeFromChunk,
    resumedBytes: Long = base.resumedBytes,
    completedAtMs: Long = base.completedAtMs,
    verified: Boolean = base.verified,
    error: String = base.error,
  ): TransferProgressSnapshot {
    val normalizedTransferredBytes = min(base.size, max(0L, transferredBytes))
    val startedAtMs = if (base.startedAtMs > 0) base.startedAtMs else System.currentTimeMillis()
    val elapsedMs = max(1L, System.currentTimeMillis() - startedAtMs)
    val bytesSinceResume = max(0L, normalizedTransferredBytes - resumedBytes)
    val speedBytesPerSecond = if (status in listOf("sending", "receiving", "verifying", "completed")) {
      bytesSinceResume.toDouble() / (elapsedMs.toDouble() / 1_000.0)
    } else {
      0.0
    }
    val remainingSeconds = when (status) {
      "completed" -> 0.0
      "failed" -> null
      else -> TransferUtils.estimateRemainingSeconds(normalizedTransferredBytes, base.size, speedBytesPerSecond)
    }

    return base.copy(
      status = status,
      transferredBytes = normalizedTransferredBytes,
      currentChunk = currentChunk,
      statusDetail = statusDetail,
      speedBytesPerSecond = speedBytesPerSecond,
      remainingSeconds = remainingSeconds,
      resumeFromChunk = resumeFromChunk,
      resumedBytes = resumedBytes,
      completedAtMs = completedAtMs,
      verified = verified,
      error = error,
    )
  }

  private fun cacheReceivedFile(transfer: IncomingTransferState, buffer: ByteArray): File {
    val safeName = transfer.name.ifBlank { "${transfer.id}.bin" }
      .replace(Regex("[^A-Za-z0-9._-]"), "_")
    val receivedDir = File(appContext.filesDir, "received-cache")
    if (!receivedDir.exists()) {
      receivedDir.mkdirs()
    }
    val target = File(receivedDir, "${transfer.id}-$safeName")
    target.writeBytes(buffer)
    return target
  }

  private fun resolveLatestReceivedArtifact(): ReceivedFileArtifact {
    latestReceivedArtifact?.let { return it }

    val summary = requireNotNull(snapshot.latestReceivedFile) { "当前还没有可导出的已接收文件" }
    val cachedFile = File(summary.cachedPath)
    require(cachedFile.exists()) { "已接收文件缓存已不存在，请重新接收该文件" }
    return ReceivedFileArtifact(
      summary = summary,
      buffer = cachedFile.readBytes(),
    ).also { artifact ->
      latestReceivedArtifact = artifact
    }
  }

  private fun restorePersistedRuntimeStateInternal() {
    transferHistory.clear()
    transferHistory += runtimeStore.loadTransferHistory()

    val restoredLatestReceivedFile = runtimeStore.loadLatestReceivedFile()
    pendingOutgoingQueue.clear()
    pendingOutgoingQueue += runtimeStore.loadOutgoingQueue()

    refreshOutgoingQueueSnapshot()
    updateSnapshot {
      copy(
        latestReceivedFile = restoredLatestReceivedFile,
        transferHistoryCount = transferHistory.size,
      )
    }

    if (restoredLatestReceivedFile != null) {
      addLog("已恢复最近接收文件缓存记录：${formatTransferLabel(restoredLatestReceivedFile.relativePath, restoredLatestReceivedFile.name)}")
    }
    if (pendingOutgoingQueue.isNotEmpty()) {
      addLog("已恢复 ${pendingOutgoingQueue.size} 项待发送队列，重新连通后会自动继续发送")
    }
  }

  private fun persistOutgoingQueueState() {
    val descriptors = buildList {
      activeOutgoingDescriptor?.let { add(it) }
      addAll(pendingOutgoingQueue)
    }
    runtimeStore.persistOutgoingQueue(descriptors)
  }

  private fun persistTransferHistoryState() {
    runtimeStore.persistTransferHistory(transferHistory.takeLast(20).asReversed())
  }

  private fun formatTransferLabel(relativePath: String, fallbackName: String): String {
    return ProtocolFormats.normalizeTransferRelativePath(relativePath, fallbackName)
      .ifBlank { fallbackName }
  }

  private fun updateSnapshot(transform: RoomConnectionSnapshot.() -> RoomConnectionSnapshot) {
    snapshot = snapshot.transform()
    listener.onStateChanged(snapshot)
  }

  private fun addLog(message: String) {
    listener.onLog(message)
  }

  private fun runSerial(block: () -> Unit) {
    executor.execute {
      try {
        block()
      } catch (error: Exception) {
        val message = error.message ?: "room controller operation failed"
        updateSnapshot {
          copy(
            lastError = message,
            feedbackLevel = "error",
            feedbackTitle = "房间控制器执行失败",
            feedbackMessage = message,
            feedbackHint = "请保留当前日志，稍后继续检查信令、房间、WebRTC 和文件传输状态。",
          )
        }
        addLog("房间控制器错误：$message")
      }
    }
  }

  private fun <T> runSerialBlocking(block: () -> T): T {
    return executor.submit<T> {
      block()
    }.get()
  }
}
