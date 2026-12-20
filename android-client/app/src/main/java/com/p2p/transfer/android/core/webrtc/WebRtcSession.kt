package com.p2p.transfer.android.core.webrtc

import android.content.Context
import com.p2p.transfer.android.core.diagnostics.ConnectionDiagnosticsSnapshot
import com.p2p.transfer.android.core.protocol.IceServer
import com.p2p.transfer.android.core.protocol.SessionDescriptionPayload
import org.webrtc.DataChannel
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class WebRtcSession(
  context: Context,
  iceServers: List<IceServer> = emptyList(),
  private val lanOnly: Boolean = false,
) {
  interface Listener {
    fun onConnectionStateChanged(state: String)
    fun onIceStateChanged(state: String)
    fun onChannelOpen()
    fun onChannelClose()
    fun onJsonMessage(message: String)
    fun onBinaryMessage(payload: ByteArray)
    fun onError(message: String)
  }

  var listener: Listener? = null

  private val peerConnectionFactory = WebRtcFactoryHolder.getFactory(context.applicationContext)
  private val peerConnection: PeerConnection
  private var controlChannel: DataChannel? = null

  init {
    val rtcConfig = PeerConnection.RTCConfiguration(if (lanOnly) emptyList() else mapIceServers(iceServers))
    peerConnection = requireNotNull(
      peerConnectionFactory.createPeerConnection(rtcConfig, createPeerConnectionObserver())
    ) { "failed to create peer connection" }
  }

  fun createOffer(): SessionDescriptionPayload {
    val channel = peerConnection.createDataChannel(
      "control",
      DataChannel.Init().apply {
        ordered = true
      }
    )
    attachDataChannel(channel)

    val offer = createLocalDescription(SessionDescription.Type.OFFER)
    waitForIceGatheringComplete()
    return SessionDescriptionPayload(sdp = requireNotNull(peerConnection.localDescription).description)
  }

  fun acceptOffer(payload: SessionDescriptionPayload): SessionDescriptionPayload {
    setRemoteDescription(SessionDescription(SessionDescription.Type.OFFER, payload.sdp))
    val answer = createLocalDescription(SessionDescription.Type.ANSWER)
    waitForIceGatheringComplete()
    return SessionDescriptionPayload(sdp = requireNotNull(peerConnection.localDescription).description)
  }

  fun acceptAnswer(payload: SessionDescriptionPayload) {
    setRemoteDescription(SessionDescription(SessionDescription.Type.ANSWER, payload.sdp))
  }

  fun sendJson(message: String) {
    val bytes = message.toByteArray(StandardCharsets.UTF_8)
    sendBuffer(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
  }

  fun sendBinary(payload: ByteArray) {
    sendBuffer(DataChannel.Buffer(ByteBuffer.wrap(payload), true))
  }

  fun isChannelOpen(): Boolean = controlChannel?.state() == DataChannel.State.OPEN

  fun bufferedAmount(): Long = controlChannel?.bufferedAmount() ?: 0L

  fun waitForChannelOpen(timeoutMs: Long = 15_000L) {
    if (isChannelOpen()) {
      return
    }

    val latch = CountDownLatch(1)
    val errorRef = AtomicReference<String?>(null)
    val callback = object : Listener {
      override fun onConnectionStateChanged(state: String) {
        if (state == "FAILED" || state == "CLOSED") {
          errorRef.compareAndSet(null, "peer connection $state before data channel opened")
          latch.countDown()
        }
      }

      override fun onIceStateChanged(state: String) = Unit
      override fun onChannelOpen() {
        latch.countDown()
      }
      override fun onChannelClose() {
        errorRef.compareAndSet(null, "peer data channel closed before becoming ready")
        latch.countDown()
      }
      override fun onJsonMessage(message: String) = Unit
      override fun onBinaryMessage(payload: ByteArray) = Unit
      override fun onError(message: String) {
        errorRef.compareAndSet(null, message)
        latch.countDown()
      }
    }

    val previousListener = listener
    listener = multiplexListeners(previousListener, callback)

    try {
      if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
        throw IllegalStateException("timed out waiting for peer data channel")
      }
    } finally {
      listener = previousListener
    }

    errorRef.get()?.let { throw IllegalStateException(it) }
    if (!isChannelOpen()) {
      throw IllegalStateException("peer data channel did not become ready")
    }
  }

  fun waitForBufferedAmountLow(limitBytes: Long = 128 * 1024L, timeoutMs: Long = 10_000L) {
    val startedAt = System.currentTimeMillis()
    while (bufferedAmount() > limitBytes) {
      if (System.currentTimeMillis() - startedAt > timeoutMs) {
        throw IllegalStateException("timed out waiting for data channel buffer to drain")
      }
      Thread.sleep(16)
    }
  }

  fun close() {
    controlChannel?.close()
    controlChannel?.dispose()
    controlChannel = null
    peerConnection.close()
    peerConnection.dispose()
  }

  fun getConnectionDiagnosticsSnapshot(): ConnectionDiagnosticsSnapshot {
    val localTypes = summarizeCandidateTypesFromSdp(peerConnection.localDescription?.description.orEmpty())
    val remoteTypes = summarizeCandidateTypesFromSdp(peerConnection.remoteDescription?.description.orEmpty())
    val inferredLocalType = localTypes.firstOrNull().orEmpty()
    val inferredRemoteType = remoteTypes.firstOrNull().orEmpty()

    return ConnectionDiagnosticsSnapshot(
      route = inferConnectionRoute(inferredLocalType, inferredRemoteType),
      localCandidateType = inferredLocalType,
      remoteCandidateType = inferredRemoteType,
      observedLocalCandidateTypes = localTypes,
      observedRemoteCandidateTypes = remoteTypes,
    )
  }

  private fun createPeerConnectionObserver(): PeerConnection.Observer {
    return object : PeerConnection.Observer {
      override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
        listener?.onConnectionStateChanged(newState.name)
      }

      override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {
        listener?.onIceStateChanged(newState.name)
      }

      override fun onDataChannel(dataChannel: DataChannel) {
        attachDataChannel(dataChannel)
      }

      override fun onIceCandidate(candidate: org.webrtc.IceCandidate) = Unit
      override fun onSignalingChange(newState: PeerConnection.SignalingState) = Unit
      override fun onIceConnectionReceivingChange(receiving: Boolean) = Unit
      override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) = Unit
      override fun onIceCandidatesRemoved(candidates: Array<out org.webrtc.IceCandidate>) = Unit
      override fun onAddStream(stream: org.webrtc.MediaStream) = Unit
      override fun onRemoveStream(stream: org.webrtc.MediaStream) = Unit
      override fun onRenegotiationNeeded() = Unit
      override fun onAddTrack(
        receiver: org.webrtc.RtpReceiver,
        mediaStreams: Array<out org.webrtc.MediaStream>
      ) = Unit
    }
  }

  private fun attachDataChannel(dataChannel: DataChannel) {
    controlChannel?.dispose()
    controlChannel = dataChannel
    dataChannel.registerObserver(
      object : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) = Unit

        override fun onStateChange() {
          when (dataChannel.state()) {
            DataChannel.State.OPEN -> listener?.onChannelOpen()
            DataChannel.State.CLOSED -> listener?.onChannelClose()
            else -> Unit
          }
        }

        override fun onMessage(buffer: DataChannel.Buffer) {
          val bytes = ByteArray(buffer.data.remaining())
          buffer.data.get(bytes)
          if (buffer.binary) {
            listener?.onBinaryMessage(bytes)
          } else {
            listener?.onJsonMessage(String(bytes, StandardCharsets.UTF_8))
          }
        }
      }
    )
  }

  private fun sendBuffer(buffer: DataChannel.Buffer) {
    val channel = controlChannel
    require(channel != null && channel.state() == DataChannel.State.OPEN) { "data channel is not open" }
    channel.send(buffer)
  }

  private fun createLocalDescription(type: SessionDescription.Type): SessionDescription {
    val observer = BlockingSdpObserver()
    when (type) {
      SessionDescription.Type.OFFER -> peerConnection.createOffer(observer, org.webrtc.MediaConstraints())
      SessionDescription.Type.ANSWER -> peerConnection.createAnswer(observer, org.webrtc.MediaConstraints())
      else -> error("unsupported local description type: $type")
    }
    val description = observer.awaitDescription()
    val setObserver = BlockingSdpObserver()
    peerConnection.setLocalDescription(setObserver, description)
    setObserver.awaitCompletion()
    return description
  }

  private fun setRemoteDescription(description: SessionDescription) {
    val observer = BlockingSdpObserver()
    peerConnection.setRemoteDescription(observer, description)
    observer.awaitCompletion()
  }

  private fun waitForIceGatheringComplete(timeoutMs: Long = 15_000L) {
    if (peerConnection.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) {
      return
    }

    val startedAt = System.currentTimeMillis()
    while (peerConnection.iceGatheringState() != PeerConnection.IceGatheringState.COMPLETE) {
      if (System.currentTimeMillis() - startedAt > timeoutMs) {
        throw IllegalStateException("timed out waiting for ICE gathering to complete")
      }
      Thread.sleep(20)
    }
  }

  private fun multiplexListeners(primary: Listener?, secondary: Listener): Listener {
    return object : Listener {
      override fun onConnectionStateChanged(state: String) {
        primary?.onConnectionStateChanged(state)
        secondary.onConnectionStateChanged(state)
      }

      override fun onIceStateChanged(state: String) {
        primary?.onIceStateChanged(state)
        secondary.onIceStateChanged(state)
      }

      override fun onChannelOpen() {
        primary?.onChannelOpen()
        secondary.onChannelOpen()
      }

      override fun onChannelClose() {
        primary?.onChannelClose()
        secondary.onChannelClose()
      }

      override fun onJsonMessage(message: String) {
        primary?.onJsonMessage(message)
        secondary.onJsonMessage(message)
      }

      override fun onBinaryMessage(payload: ByteArray) {
        primary?.onBinaryMessage(payload)
        secondary.onBinaryMessage(payload)
      }

      override fun onError(message: String) {
        primary?.onError(message)
        secondary.onError(message)
      }
    }
  }

  private fun mapIceServers(servers: List<IceServer>): List<PeerConnection.IceServer> {
    return servers.mapNotNull { server ->
      val urls = server.urls.filter { it.isNotBlank() }
      if (urls.isEmpty()) {
        null
      } else {
        PeerConnection.IceServer.builder(urls).createIceServer()
      }
    }
  }

  private fun summarizeCandidateTypesFromSdp(sdp: String): List<String> {
    val candidateTypes = sdp
      .lineSequence()
      .map { it.trim() }
      .filter { it.startsWith("a=candidate:") || it.startsWith("candidate:") }
      .mapNotNull { line ->
        Regex("""\btyp\s+(host|srflx|prflx|relay)\b""", RegexOption.IGNORE_CASE)
          .find(line)
          ?.groupValues
          ?.getOrNull(1)
          ?.lowercase()
      }
      .distinct()
      .toMutableList()

    val order = listOf("host", "srflx", "prflx", "relay")
    candidateTypes.sortWith(compareBy({ order.indexOf(it).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE }, { it }))
    return candidateTypes
  }

  private fun inferConnectionRoute(localCandidateType: String, remoteCandidateType: String): String {
    return when {
      localCandidateType == "relay" || remoteCandidateType == "relay" -> "turn_relay"
      localCandidateType == "host" && remoteCandidateType == "host" -> "lan_host"
      localCandidateType in setOf("srflx", "prflx") || remoteCandidateType in setOf("srflx", "prflx") -> "public_p2p"
      localCandidateType.isNotBlank() || remoteCandidateType.isNotBlank() -> "direct_unknown"
      else -> "unknown"
    }
  }

  private class BlockingSdpObserver : SdpObserver {
    private val latch = CountDownLatch(1)
    private val descriptionRef = AtomicReference<SessionDescription?>(null)
    private val errorRef = AtomicReference<String?>(null)

    override fun onCreateSuccess(sessionDescription: SessionDescription) {
      descriptionRef.set(sessionDescription)
      latch.countDown()
    }

    override fun onSetSuccess() {
      latch.countDown()
    }

    override fun onCreateFailure(error: String) {
      errorRef.set(error)
      latch.countDown()
    }

    override fun onSetFailure(error: String) {
      errorRef.set(error)
      latch.countDown()
    }

    fun awaitDescription(timeoutMs: Long = 15_000L): SessionDescription {
      awaitCompletion(timeoutMs)
      return requireNotNull(descriptionRef.get()) { "session description was not created" }
    }

    fun awaitCompletion(timeoutMs: Long = 15_000L) {
      if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
        throw IllegalStateException("timed out waiting for SDP operation")
      }
      errorRef.get()?.let { throw IllegalStateException(it) }
    }
  }

  private object WebRtcFactoryHolder {
    @Volatile
    private var peerConnectionFactory: PeerConnectionFactory? = null

    @Synchronized
    fun getFactory(context: Context): PeerConnectionFactory {
      val existing = peerConnectionFactory
      if (existing != null) {
        return existing
      }

      PeerConnectionFactory.initialize(
        PeerConnectionFactory.InitializationOptions.builder(context)
          .createInitializationOptions()
      )

      return PeerConnectionFactory.builder()
        .createPeerConnectionFactory()
        .also { peerConnectionFactory = it }
    }
  }
}
