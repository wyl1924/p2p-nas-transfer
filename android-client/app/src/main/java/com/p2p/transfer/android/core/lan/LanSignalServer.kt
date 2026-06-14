package com.p2p.transfer.android.core.lan

import com.p2p.transfer.android.core.protocol.P2PProtocol
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import com.p2p.transfer.android.core.protocol.SessionDescriptionPayload
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class LanSignalServer(
  private val handler: Handler,
) {
  interface Handler {
    fun onOfferRequest(request: LanOfferRequest): SessionDescriptionPayload
  }

  private val acceptExecutor = Executors.newSingleThreadExecutor()
  private val requestExecutor = Executors.newCachedThreadPool()
  private val busy = AtomicBoolean(false)

  @Volatile
  private var serverSocket: ServerSocket? = null

  @Volatile
  private var receiverSession: com.p2p.transfer.android.core.protocol.LanPairingSession? = null

  fun start(): Int {
    if (serverSocket != null) {
      return requireNotNull(serverSocket).localPort
    }

    val nextServerSocket = ServerSocket(0)
    serverSocket = nextServerSocket
    acceptExecutor.execute {
      acceptLoop(nextServerSocket)
    }
    return nextServerSocket.localPort
  }

  fun stop() {
    receiverSession = null
    serverSocket?.close()
    serverSocket = null
    busy.set(false)
  }

  fun release() {
    stop()
    acceptExecutor.shutdownNow()
    requestExecutor.shutdownNow()
  }

  fun setReceiverSession(session: com.p2p.transfer.android.core.protocol.LanPairingSession?) {
    receiverSession = session
  }

  fun getReceiverSession(): com.p2p.transfer.android.core.protocol.LanPairingSession? = receiverSession

  fun currentPort(): Int? = serverSocket?.localPort

  private fun acceptLoop(listeningSocket: ServerSocket) {
    while (serverSocket === listeningSocket && !listeningSocket.isClosed) {
      try {
        val socket = listeningSocket.accept()
        requestExecutor.execute {
          handleClient(socket)
        }
      } catch (_: IOException) {
        return
      }
    }
  }

  private fun handleClient(socket: Socket) {
    socket.use { client ->
      client.soTimeout = P2PProtocol.LAN_SIGNAL_TIMEOUT_MS.toInt()
      val input = BufferedInputStream(client.getInputStream())
      val output = BufferedOutputStream(client.getOutputStream())

      try {
        val request = readHttpRequest(input)
        when {
          request.method == "OPTIONS" -> {
            writeJson(output, 204, "")
          }
          request.method == "GET" && request.path == "/health" -> {
            writeJson(output, 200, """{"status":"ok"}""")
          }
          request.method != "POST" || request.path != "/pair/offer" -> {
            writeJson(output, 404, """{"error":"not_found"}""")
          }
          else -> {
            handleOfferRequest(request, client, output)
          }
        }
      } catch (_: IOException) {
      } catch (error: Exception) {
        writeJson(
          output,
          500,
          JSONObject()
            .put("error", "internal_error")
            .put("message", error.message ?: "LAN signaling failed")
            .toString(),
        )
      }
    }
  }

  private fun handleOfferRequest(
    request: HttpRequest,
    client: Socket,
    output: BufferedOutputStream,
  ) {
    val session = receiverSession
    if (session == null) {
      writeError(output, LanErrorResponse(503, "receiver_inactive", "当前设备未开启局域网接收。"))
      return
    }

    if (ProtocolFormats.isLanPairingSessionExpired(session.expiresAt)) {
      writeError(output, LanErrorResponse(410, "pairing_expired", "当前局域网配对口令已过期，请等待对端刷新后重试。"))
      return
    }

    if (request.query["token"] != session.pairingToken) {
      writeError(output, LanErrorResponse(403, "invalid_pairing_token", "当前局域网配对令牌无效，请从附近设备列表重新发起连接。"))
      return
    }

    if (request.query["code"] != session.pairingCode) {
      writeError(output, LanErrorResponse(403, "invalid_pairing_code", "局域网配对码已变化，请重新选择对端设备。"))
      return
    }

    if (!busy.compareAndSet(false, true)) {
      writeError(output, LanErrorResponse(409, "receiver_busy", "当前设备正在处理另一条局域网连接，请稍后再试。"))
      return
    }

    try {
      val payload = JSONObject(request.body.ifBlank { "{}" })
      val requestId = payload.optString("requestId").trim()
      val type = payload.optString("type").trim()
      val sdp = payload.optString("sdp").trim()
      if (requestId.isEmpty() || type != "offer" || sdp.isEmpty()) {
        writeJson(output, 400, """{"error":"invalid_offer_payload"}""")
        return
      }

      val offerRequest = LanOfferRequest(
        requestId = requestId,
        offer = LanOfferPayload(
          requestId = requestId,
          type = type,
          sdp = sdp,
          fromPeerId = payload.optString("fromPeerId").trim(),
          fromDeviceName = payload.optString("fromDeviceName").trim(),
        ),
        remoteAddress = client.inetAddress?.hostAddress.orEmpty(),
      )

      val answer = requestExecutor.submit<SessionDescriptionPayload> {
        handler.onOfferRequest(offerRequest)
      }.get(P2PProtocol.LAN_SIGNAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)

      writeJson(
        output,
        200,
        JSONObject()
          .put("type", "answer")
          .put("sdp", answer.sdp)
          .toString(),
      )
    } catch (error: LanSignalRequestException) {
      writeError(output, error.response)
    } catch (error: Exception) {
      writeError(
        output,
        LanErrorResponse(
          statusCode = 504,
          error = "timeout",
          message = error.message ?: "LAN signaling timed out",
        ),
      )
    } finally {
      busy.set(false)
    }
  }

  private fun writeError(output: BufferedOutputStream, error: LanErrorResponse) {
    writeJson(
      output,
      error.statusCode,
      JSONObject()
        .put("error", error.error)
        .put("message", error.message)
        .toString(),
    )
  }

  private fun writeJson(output: BufferedOutputStream, statusCode: Int, body: String) {
    val bodyBytes = body.toByteArray(StandardCharsets.UTF_8)
    val response = buildString {
      append("HTTP/1.1 ")
      append(statusCode)
      append(' ')
      append(reasonPhrase(statusCode))
      append("\r\n")
      append("Content-Type: application/json; charset=utf-8\r\n")
      append("Access-Control-Allow-Origin: *\r\n")
      append("Access-Control-Allow-Headers: Content-Type\r\n")
      append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
      append("Content-Length: ")
      append(bodyBytes.size)
      append("\r\n")
      append("Connection: close\r\n")
      append("\r\n")
    }.toByteArray(StandardCharsets.UTF_8)

    output.write(response)
    if (bodyBytes.isNotEmpty()) {
      output.write(bodyBytes)
    }
    output.flush()
  }

  private fun readHttpRequest(input: BufferedInputStream): HttpRequest {
    val headerBytes = ByteArrayOutputStream()
    var matched = 0

    while (true) {
      val next = input.read()
      if (next == -1) {
        throw IOException("client closed connection")
      }
      headerBytes.write(next)
      matched = when {
        matched == 0 && next == '\r'.code -> 1
        matched == 1 && next == '\n'.code -> 2
        matched == 2 && next == '\r'.code -> 3
        matched == 3 && next == '\n'.code -> 4
        next == '\r'.code -> 1
        else -> 0
      }
      if (matched == 4) {
        break
      }
    }

    val headerText = headerBytes.toString(StandardCharsets.UTF_8.name())
    val headerLines = headerText.split("\r\n").filter { it.isNotBlank() }
    val requestLine = headerLines.firstOrNull()?.trim().orEmpty()
    val method = requestLine.substringBefore(' ').trim().uppercase()
    val rawPath = requestLine.substringAfter(' ', missingDelimiterValue = "").substringBefore(' ').trim()
    val path = rawPath.substringBefore('?')
    val query = parseQuery(rawPath.substringAfter('?', missingDelimiterValue = ""))
    val headers = linkedMapOf<String, String>()
    headerLines.drop(1).forEach { line ->
      val name = line.substringBefore(':', missingDelimiterValue = "").trim().lowercase()
      val value = line.substringAfter(':', missingDelimiterValue = "").trim()
      if (name.isNotEmpty()) {
        headers[name] = value
      }
    }

    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
    val bodyBytes = ByteArray(contentLength)
    var offset = 0
    while (offset < contentLength) {
      val count = input.read(bodyBytes, offset, contentLength - offset)
      if (count == -1) {
        throw IOException("unexpected end of stream")
      }
      offset += count
    }

    return HttpRequest(
      method = method,
      path = path,
      query = query,
      body = if (contentLength > 0) String(bodyBytes, StandardCharsets.UTF_8) else "",
    )
  }

  private fun parseQuery(query: String): Map<String, String> {
    if (query.isBlank()) {
      return emptyMap()
    }

    return query.split('&')
      .mapNotNull { entry ->
        val key = entry.substringBefore('=', "").trim()
        if (key.isEmpty()) {
          return@mapNotNull null
        }
        val value = entry.substringAfter('=', "")
        URLDecoder.decode(key, StandardCharsets.UTF_8.name()) to URLDecoder.decode(value, StandardCharsets.UTF_8.name())
      }
      .toMap()
  }

  private fun reasonPhrase(statusCode: Int): String {
    return when (statusCode) {
      200 -> "OK"
      204 -> "No Content"
      400 -> "Bad Request"
      403 -> "Forbidden"
      404 -> "Not Found"
      409 -> "Conflict"
      410 -> "Gone"
      503 -> "Service Unavailable"
      504 -> "Gateway Timeout"
      else -> "Error"
    }
  }

  private data class HttpRequest(
    val method: String,
    val path: String,
    val query: Map<String, String>,
    val body: String,
  )
}
