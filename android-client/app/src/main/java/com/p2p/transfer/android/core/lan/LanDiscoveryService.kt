package com.p2p.transfer.android.core.lan

import android.content.Context
import android.net.wifi.WifiManager
import com.p2p.transfer.android.core.protocol.P2PProtocol
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class LanDiscoveryService(
  context: Context,
  private val peerId: String,
  private val listener: Listener,
) {
  interface Listener {
    fun onPeersUpdated(peers: List<LanDiscoveredPeer>)
    fun onError(message: String, throwable: Throwable? = null)
  }

  private val appContext = context.applicationContext
  private val scheduler: ScheduledExecutorService = Executors.newScheduledThreadPool(2)
  private val peers = ConcurrentHashMap<String, LanDiscoveredPeer>()
  private val multicastLock: WifiManager.MulticastLock? by lazy {
    val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    wifiManager?.createMulticastLock("p2p-transfer-lan-discovery")?.apply {
      setReferenceCounted(false)
    }
  }

  @Volatile
  private var socket: MulticastSocket? = null

  @Volatile
  private var metadata: DiscoveryMetadata? = null

  @Volatile
  private var announceFuture: ScheduledFuture<*>? = null

  @Volatile
  private var pruneFuture: ScheduledFuture<*>? = null

  private data class DiscoveryMetadata(
    val deviceName: String,
    val signalPort: Int,
    val pairingToken: String,
    val pairingCode: String,
    val expiresAt: Long,
  )

  fun start(
    deviceName: String,
    signalPort: Int,
    pairingToken: String,
    pairingCode: String,
    expiresAt: Long,
  ) {
    metadata = DiscoveryMetadata(
      deviceName = deviceName,
      signalPort = signalPort,
      pairingToken = pairingToken,
      pairingCode = pairingCode,
      expiresAt = expiresAt,
    )

    if (socket != null) {
      announceNow()
      return
    }

    multicastLock?.acquire()
    val group = InetAddress.getByName(P2PProtocol.DISCOVERY_MULTICAST_ADDRESS)
    val nextSocket = MulticastSocket(P2PProtocol.DISCOVERY_PORT).apply {
      reuseAddress = true
      timeToLive = 1
      joinGroup(group)
    }

    socket = nextSocket
    scheduler.execute {
      receiveLoop(nextSocket)
    }
    announceFuture?.cancel(false)
    pruneFuture?.cancel(false)
    announceFuture = scheduler.scheduleAtFixedRate(
      { announceSafely() },
      0,
      P2PProtocol.DISCOVERY_ANNOUNCE_INTERVAL_MS,
      TimeUnit.MILLISECONDS,
    )
    pruneFuture = scheduler.scheduleAtFixedRate(
      { prunePeers() },
      1,
      1,
      TimeUnit.SECONDS,
    )
    announceNow()
  }

  fun stop() {
    announceFuture?.cancel(false)
    announceFuture = null
    pruneFuture?.cancel(false)
    pruneFuture = null
    socket?.let { currentSocket ->
      socket = null
      try {
        currentSocket.leaveGroup(InetAddress.getByName(P2PProtocol.DISCOVERY_MULTICAST_ADDRESS))
      } catch (_: Exception) {
      }
      currentSocket.close()
    }
    multicastLock?.let { lock ->
      if (lock.isHeld) {
        lock.release()
      }
    }
    peers.clear()
    listener.onPeersUpdated(emptyList())
  }

  fun listPeers(): List<LanDiscoveredPeer> {
    return peers.values.sortedBy { it.deviceName.lowercase() }
  }

  fun release() {
    stop()
    scheduler.shutdownNow()
  }

  fun announceNow() {
    val currentSocket = socket ?: return
    val currentMetadata = metadata ?: return
    val announcement = ProtocolFormats.createDiscoveryAnnouncement(
      peerId = peerId,
      deviceName = currentMetadata.deviceName,
      signalPort = currentMetadata.signalPort,
      pairingToken = currentMetadata.pairingToken,
      pairingCode = currentMetadata.pairingCode,
      expiresAt = currentMetadata.expiresAt,
    )
    val payload = ProtocolFormats.encodeDiscoveryAnnouncement(announcement)
    val bytes = payload.toByteArray(StandardCharsets.UTF_8)
    val packet = DatagramPacket(
      bytes,
      bytes.size,
      InetAddress.getByName(P2PProtocol.DISCOVERY_MULTICAST_ADDRESS),
      P2PProtocol.DISCOVERY_PORT,
    )
    currentSocket.send(packet)
  }

  private fun announceSafely() {
    try {
      announceNow()
    } catch (error: Exception) {
      listener.onError("局域网广播发送失败", error)
    }
  }

  private fun receiveLoop(currentSocket: MulticastSocket) {
    while (socket === currentSocket && !currentSocket.isClosed) {
      try {
        val buffer = ByteArray(4 * 1024)
        val packet = DatagramPacket(buffer, buffer.size)
        currentSocket.receive(packet)
        handlePacket(packet)
      } catch (error: SocketException) {
        if (socket === currentSocket) {
          listener.onError("局域网发现监听已关闭", error)
        }
        return
      } catch (error: Exception) {
        listener.onError("局域网发现报文解析失败", error)
      }
    }
  }

  private fun handlePacket(packet: DatagramPacket) {
    val rawMessage = String(packet.data, 0, packet.length, StandardCharsets.UTF_8)
    val announcement = ProtocolFormats.parseDiscoveryAnnouncement(rawMessage)
    if (announcement.peerId == peerId) {
      return
    }

    peers[announcement.peerId] = LanDiscoveredPeer(
      peerId = announcement.peerId,
      deviceName = announcement.deviceName,
      signalPort = announcement.signalPort,
      pairingToken = announcement.pairingToken,
      pairingCode = announcement.pairingCode,
      expiresAt = announcement.expiresAt,
      address = packet.address?.hostAddress.orEmpty(),
      lastSeenAt = System.currentTimeMillis(),
    )
    listener.onPeersUpdated(listPeers())
  }

  private fun prunePeers() {
    val now = System.currentTimeMillis()
    var changed = false

    peers.entries.removeIf { (_, peer) ->
      val expired = now - peer.lastSeenAt > P2PProtocol.DISCOVERY_PEER_TTL_MS
      if (expired) {
        changed = true
      }
      expired
    }

    if (changed) {
      listener.onPeersUpdated(listPeers())
    }
  }
}
