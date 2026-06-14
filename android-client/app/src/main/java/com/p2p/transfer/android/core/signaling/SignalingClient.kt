package com.p2p.transfer.android.core.signaling

import com.p2p.transfer.android.core.protocol.CreateRoomPayload
import com.p2p.transfer.android.core.protocol.IceCandidatePayload
import com.p2p.transfer.android.core.protocol.JoinRoomPayload
import com.p2p.transfer.android.core.protocol.SessionDescriptionPayload
import com.p2p.transfer.android.core.protocol.SignalJsonCodec
import com.p2p.transfer.android.core.protocol.SignalServerEvent
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SignalingClient(
  private val listener: Listener,
  private val okHttpClient: OkHttpClient = defaultClient(),
) {
  interface Listener {
    fun onOpen()
    fun onClosed(code: Int, reason: String)
    fun onEvent(event: SignalServerEvent)
    fun onFailure(message: String, throwable: Throwable? = null)
  }

  @Volatile
  private var webSocket: WebSocket? = null

  @Volatile
  private var connected = false

  @Volatile
  private var currentUrl: String = ""

  fun connect(url: String, timeoutMs: Long = 10_000L) {
    if (connected && currentUrl == url && webSocket != null) {
      return
    }

    disconnect()

    val connectLatch = CountDownLatch(1)
    val connectionFailure = AtomicReference<Throwable?>(null)
    val request = Request.Builder().url(url).build()

    val nextSocket = okHttpClient.newWebSocket(
      request,
      object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
          this@SignalingClient.webSocket = webSocket
          connected = true
          currentUrl = url
          listener.onOpen()
          connectLatch.countDown()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
          try {
            listener.onEvent(SignalJsonCodec.decodeServerEvent(text))
          } catch (error: Exception) {
            listener.onFailure(error.message ?: "failed to parse signaling message", error)
          }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
          webSocket.close(code, reason)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
          connected = false
          if (this@SignalingClient.webSocket === webSocket) {
            this@SignalingClient.webSocket = null
          }
          listener.onClosed(code, reason)
          connectLatch.countDown()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
          connected = false
          if (this@SignalingClient.webSocket === webSocket) {
            this@SignalingClient.webSocket = null
          }
          connectionFailure.set(t)
          listener.onFailure(t.message ?: "failed to connect to signaling server", t)
          connectLatch.countDown()
        }
      }
    )

    webSocket = nextSocket

    if (!connectLatch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
      nextSocket.cancel()
      webSocket = null
      connected = false
      throw IllegalStateException("timed out connecting to signaling server")
    }

    val failure = connectionFailure.get()
    if (failure != null) {
      throw IllegalStateException(failure.message ?: "failed to connect to signaling server", failure)
    }

    if (!connected) {
      throw IllegalStateException("signaling socket closed before becoming ready")
    }
  }

  fun disconnect() {
    webSocket?.close(1000, "client disconnect")
    webSocket = null
    connected = false
    currentUrl = ""
  }

  fun isConnected(): Boolean = connected

  fun url(): String = currentUrl

  fun createRoom(payload: CreateRoomPayload = CreateRoomPayload()) {
    sendRaw(SignalJsonCodec.encodeCreateRoom(payload))
  }

  fun joinRoom(roomId: String) {
    sendRaw(SignalJsonCodec.encodeJoinRoom(JoinRoomPayload(roomId = roomId)))
  }

  fun sendOffer(payload: SessionDescriptionPayload) {
    sendRaw(SignalJsonCodec.encodeOffer(payload))
  }

  fun sendAnswer(payload: SessionDescriptionPayload) {
    sendRaw(SignalJsonCodec.encodeAnswer(payload))
  }

  fun sendIceCandidate(payload: IceCandidatePayload) {
    sendRaw(SignalJsonCodec.encodeIceCandidate(payload))
  }

  fun sendPing() {
    sendRaw(SignalJsonCodec.encodePing())
  }

  private fun sendRaw(message: String) {
    val socket = webSocket
    require(connected && socket != null) { "signaling connection is not open" }
    socket.send(message)
  }

  companion object {
    private fun defaultClient(): OkHttpClient {
      return OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    }
  }
}
