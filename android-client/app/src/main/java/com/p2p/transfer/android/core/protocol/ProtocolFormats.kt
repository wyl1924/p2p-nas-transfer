package com.p2p.transfer.android.core.protocol

import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

private val roomCodeRegex = Regex("^[0-9]{6}$")
private val pairingCodeRegex = Regex("^[0-9]{4}$")
private val tokenRandom = SecureRandom()

data class RoomInvitePayload(
  val roomId: String,
  val signalUrl: String,
)

data class LanPairingSession(
  val pairingToken: String,
  val pairingCode: String,
  val expiresAt: Long,
)

data class DiscoveryAnnouncement(
  val kind: String = "announce",
  val protocolVersion: Int = 1,
  val peerId: String,
  val deviceName: String,
  val signalPort: Int,
  val pairingToken: String,
  val pairingCode: String,
  val expiresAt: Long,
  val announcedAt: Long,
)

object ProtocolFormats {
  fun normalizeRoomCode(value: String?): String = value.orEmpty().trim()

  fun isValidRoomCode(value: String?): Boolean = roomCodeRegex.matches(normalizeRoomCode(value))

  fun normalizeSignalUrl(value: String?): String {
    val raw = value.orEmpty().trim()
    if (raw.isEmpty()) {
      return ""
    }

    return when {
      raw.startsWith("ws://") || raw.startsWith("wss://") -> raw
      raw.startsWith("http://") -> "ws://${raw.removePrefix("http://")}"
      raw.startsWith("https://") -> "wss://${raw.removePrefix("https://")}"
      else -> "ws://$raw"
    }
  }

  fun normalizeTransferRelativePath(value: String?, fallbackName: String = ""): String {
    val normalized = value.orEmpty()
      .trim()
      .replace('\\', '/')
      .replace(Regex("^\\./+"), "")

    val segments = normalized.split('/')
      .map { it.trim() }
      .filter { it.isNotEmpty() && it != "." && it != ".." }

    if (segments.isNotEmpty()) {
      return segments.joinToString("/")
    }

    return fallbackName.trim()
      .replace('\\', '/')
      .split('/')
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .joinToString("/")
  }

  fun generatePairingToken(): String {
    val bytes = ByteArray(16)
    tokenRandom.nextBytes(bytes)
    return bytes.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
  }

  fun generatePairingCode(): String = tokenRandom.nextInt(10_000).toString().padStart(4, '0')

  fun createLanPairingSession(
    pairingToken: String = generatePairingToken(),
    pairingCode: String = generatePairingCode(),
    ttlMs: Long = P2PProtocol.LAN_PAIRING_SESSION_TTL_MS,
    now: Long = System.currentTimeMillis(),
  ): LanPairingSession {
    require(pairingToken.isNotBlank()) { "pairingToken is required" }
    require(pairingCodeRegex.matches(pairingCode.trim())) { "pairingCode must be a 4 digit code" }
    require(ttlMs > 0) { "ttlMs must be a positive number" }
    require(now > 0) { "now must be a positive timestamp" }

    return LanPairingSession(
      pairingToken = pairingToken.trim(),
      pairingCode = pairingCode.trim(),
      expiresAt = now + ttlMs,
    )
  }

  fun isLanPairingSessionExpired(expiresAt: Long, now: Long = System.currentTimeMillis()): Boolean {
    return expiresAt > 0 && expiresAt <= now
  }

  fun createRoomInvitePayload(roomId: String, signalUrl: String): String {
    val normalizedRoomCode = normalizeRoomCode(roomId)
    require(isValidRoomCode(normalizedRoomCode)) { "roomId must be a 6 digit code" }

    val normalizedSignalUrl = normalizeSignalUrl(signalUrl)
    require(normalizedSignalUrl.isNotEmpty()) { "signalUrl is required" }

    val room = urlEncode(normalizedRoomCode)
    val signal = urlEncode(normalizedSignalUrl)
    return "${P2PProtocol.ROOM_INVITE_URI_PREFIX}?room=$room&signal=$signal"
  }

  fun parseRoomInvitePayload(value: String?): RoomInvitePayload {
    val raw = value.orEmpty().trim()
    require(raw.isNotEmpty()) { "invite payload is required" }

    if (isValidRoomCode(raw)) {
      return RoomInvitePayload(
        roomId = normalizeRoomCode(raw),
        signalUrl = "",
      )
    }

    require(raw.startsWith("${P2PProtocol.ROOM_INVITE_URI_PREFIX}?")) { "invite payload format is invalid" }

    val params = parseQueryString(raw.substringAfter('?'))
    val roomId = normalizeRoomCode(params["room"])
    val signalUrl = normalizeSignalUrl(params["signal"])

    require(isValidRoomCode(roomId)) { "invite payload room code is invalid" }
    require(signalUrl.isNotEmpty()) { "invite payload signal url is missing" }

    return RoomInvitePayload(roomId = roomId, signalUrl = signalUrl)
  }

  fun createDiscoveryAnnouncement(
    peerId: String,
    deviceName: String,
    signalPort: Int,
    pairingToken: String,
    pairingCode: String,
    expiresAt: Long,
    protocolVersion: Int = 1,
    announcedAt: Long = System.currentTimeMillis(),
  ): DiscoveryAnnouncement {
    require(peerId.isNotBlank()) { "peerId is required" }
    require(deviceName.isNotBlank()) { "deviceName is required" }
    require(signalPort > 0) { "signalPort must be a positive integer" }
    require(expiresAt > 0) { "expiresAt must be a positive integer" }

    return DiscoveryAnnouncement(
      protocolVersion = protocolVersion,
      peerId = peerId,
      deviceName = deviceName,
      signalPort = signalPort,
      pairingToken = pairingToken,
      pairingCode = pairingCode,
      expiresAt = expiresAt,
      announcedAt = announcedAt,
    )
  }

  fun encodeDiscoveryAnnouncement(announcement: DiscoveryAnnouncement): String {
    return JSONObject()
      .put("kind", announcement.kind)
      .put("protocolVersion", announcement.protocolVersion)
      .put("peerId", announcement.peerId)
      .put("deviceName", announcement.deviceName)
      .put("signalPort", announcement.signalPort)
      .put("pairingToken", announcement.pairingToken)
      .put("pairingCode", announcement.pairingCode)
      .put("expiresAt", announcement.expiresAt)
      .put("announcedAt", announcement.announcedAt)
      .toString()
  }

  fun parseDiscoveryAnnouncement(rawValue: String): DiscoveryAnnouncement {
    val payload = JSONObject(rawValue)
    require(payload.optString("kind").trim() == "announce") { "unsupported discovery message" }

    val peerId = payload.optString("peerId").trim()
    val deviceName = payload.optString("deviceName").trim()
    require(peerId.isNotEmpty()) { "discovery message is incomplete" }
    require(deviceName.isNotEmpty()) { "discovery message is incomplete" }

    return DiscoveryAnnouncement(
      kind = "announce",
      protocolVersion = payload.optInt("protocolVersion", 1),
      peerId = peerId,
      deviceName = deviceName,
      signalPort = payload.optInt("signalPort"),
      pairingToken = payload.optString("pairingToken").trim(),
      pairingCode = payload.optString("pairingCode").trim(),
      expiresAt = payload.optLong("expiresAt"),
      announcedAt = payload.optLong("announcedAt"),
    )
  }

  private fun parseQueryString(query: String): Map<String, String> {
    if (query.isBlank()) {
      return emptyMap()
    }

    return query.split('&')
      .mapNotNull { entry ->
        val key = entry.substringBefore('=', missingDelimiterValue = "").trim()
        if (key.isEmpty()) {
          return@mapNotNull null
        }

        val value = entry.substringAfter('=', missingDelimiterValue = "")
        urlDecode(key) to urlDecode(value)
      }
      .toMap()
  }

  private fun urlEncode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8.toString())

  private fun urlDecode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8.toString())
}
