package com.p2p.transfer.android.core.protocol

import org.json.JSONArray
import org.json.JSONObject

sealed interface SignalServerEvent {
  data class RoomCreated(val payload: RoomCreatedPayload) : SignalServerEvent
  data class RoomJoined(val payload: RoomJoinedPayload) : SignalServerEvent
  data class PeerJoined(val payload: PeerJoinedPayload) : SignalServerEvent
  data class Offer(val payload: SessionDescriptionPayload) : SignalServerEvent
  data class Answer(val payload: SessionDescriptionPayload) : SignalServerEvent
  data class IceCandidate(val payload: IceCandidatePayload) : SignalServerEvent
  data class PeerLeft(val payload: PeerLeftPayload) : SignalServerEvent
  data class Pong(val status: String = "ok") : SignalServerEvent
  data class Error(val payload: ErrorPayload) : SignalServerEvent
  data class Unknown(val type: String, val payload: JSONObject?) : SignalServerEvent
}

object SignalJsonCodec {
  fun encodeCreateRoom(payload: CreateRoomPayload): String {
    return encodeEnvelope(
      type = MessageType.CREATE_ROOM.wireValue,
      payload = JSONObject().apply {
        if (!payload.deviceName.isNullOrBlank()) {
          put("deviceName", payload.deviceName)
        }
      },
    )
  }

  fun encodeJoinRoom(payload: JoinRoomPayload): String {
    return encodeEnvelope(
      type = MessageType.JOIN_ROOM.wireValue,
      payload = JSONObject().put("roomId", payload.roomId),
    )
  }

  fun encodeOffer(payload: SessionDescriptionPayload): String {
    return encodeEnvelope(
      type = MessageType.OFFER.wireValue,
      payload = JSONObject().put("sdp", payload.sdp),
    )
  }

  fun encodeAnswer(payload: SessionDescriptionPayload): String {
    return encodeEnvelope(
      type = MessageType.ANSWER.wireValue,
      payload = JSONObject().put("sdp", payload.sdp),
    )
  }

  fun encodeIceCandidate(payload: IceCandidatePayload): String {
    return encodeEnvelope(
      type = MessageType.ICE_CANDIDATE.wireValue,
      payload = JSONObject().apply {
        put("candidate", payload.candidate)
        if (!payload.sdpMid.isNullOrBlank()) {
          put("sdpMid", payload.sdpMid)
        }
        if (payload.sdpMLineIndex != null) {
          put("sdpMLineIndex", payload.sdpMLineIndex)
        }
      },
    )
  }

  fun encodePing(sentAt: Long = System.currentTimeMillis()): String {
    return encodeEnvelope(
      type = MessageType.PING.wireValue,
      payload = JSONObject().put("sentAt", sentAt),
    )
  }

  fun decodeServerEvent(rawMessage: String): SignalServerEvent {
    val envelope = JSONObject(rawMessage)
    val type = envelope.optString("type").trim()
    val payload = envelope.optJSONObject("payload")

    return when (MessageType.fromWireValue(type)) {
      MessageType.ROOM_CREATED -> SignalServerEvent.RoomCreated(parseRoomCreatedPayload(payload))
      MessageType.ROOM_JOINED -> SignalServerEvent.RoomJoined(parseRoomJoinedPayload(payload))
      MessageType.PEER_JOINED -> SignalServerEvent.PeerJoined(parsePeerJoinedPayload(payload))
      MessageType.OFFER -> SignalServerEvent.Offer(parseSessionDescriptionPayload(payload))
      MessageType.ANSWER -> SignalServerEvent.Answer(parseSessionDescriptionPayload(payload))
      MessageType.ICE_CANDIDATE -> SignalServerEvent.IceCandidate(parseIceCandidatePayload(payload))
      MessageType.PEER_LEFT -> SignalServerEvent.PeerLeft(parsePeerLeftPayload(payload))
      MessageType.PONG -> SignalServerEvent.Pong(payload?.optString("status").orEmpty().ifBlank { "ok" })
      MessageType.ERROR -> SignalServerEvent.Error(parseErrorPayload(payload))
      null, MessageType.CREATE_ROOM, MessageType.JOIN_ROOM, MessageType.PING -> SignalServerEvent.Unknown(type, payload)
    }
  }

  fun parseIceServers(payload: JSONObject?, fieldName: String = "iceServers"): List<IceServer> {
    val servers = payload?.optJSONArray(fieldName) ?: JSONArray()
    return buildList {
      for (index in 0 until servers.length()) {
        val server = servers.optJSONObject(index) ?: continue
        add(IceServer(urls = parseUrls(server.opt("urls"))))
      }
    }
  }

  private fun encodeEnvelope(type: String, payload: JSONObject): String {
    return JSONObject()
      .put("type", type)
      .put("payload", payload)
      .toString()
  }

  private fun parseRoomCreatedPayload(payload: JSONObject?): RoomCreatedPayload {
    requireNotNull(payload) { "room_created payload is required" }
    return RoomCreatedPayload(
      roomId = payload.optString("roomId"),
      clientId = payload.optString("clientId"),
      iceServers = parseIceServers(payload),
      expiresAt = payload.optLong("expiresAt"),
    )
  }

  private fun parseRoomJoinedPayload(payload: JSONObject?): RoomJoinedPayload {
    requireNotNull(payload) { "room_joined payload is required" }
    return RoomJoinedPayload(
      roomId = payload.optString("roomId"),
      clientId = payload.optString("clientId"),
      iceServers = parseIceServers(payload),
      expiresAt = payload.optLong("expiresAt"),
    )
  }

  private fun parsePeerJoinedPayload(payload: JSONObject?): PeerJoinedPayload {
    requireNotNull(payload) { "peer_joined payload is required" }
    return PeerJoinedPayload(
      roomId = payload.optString("roomId"),
      peerClientId = payload.optString("peerClientId"),
    )
  }

  private fun parseSessionDescriptionPayload(payload: JSONObject?): SessionDescriptionPayload {
    requireNotNull(payload) { "session description payload is required" }
    return SessionDescriptionPayload(
      sdp = payload.optString("sdp"),
    )
  }

  private fun parseIceCandidatePayload(payload: JSONObject?): IceCandidatePayload {
    requireNotNull(payload) { "ice_candidate payload is required" }
    return IceCandidatePayload(
      candidate = payload.optString("candidate"),
      sdpMid = payload.optString("sdpMid").ifBlank { null },
      sdpMLineIndex = if (payload.has("sdpMLineIndex")) payload.optInt("sdpMLineIndex") else null,
    )
  }

  private fun parsePeerLeftPayload(payload: JSONObject?): PeerLeftPayload {
    requireNotNull(payload) { "peer_left payload is required" }
    return PeerLeftPayload(
      roomId = payload.optString("roomId"),
      clientId = payload.optString("clientId"),
      roomClosed = payload.optBoolean("roomClosed", false),
    )
  }

  private fun parseErrorPayload(payload: JSONObject?): ErrorPayload {
    requireNotNull(payload) { "error payload is required" }
    return ErrorPayload(
      code = payload.optString("code"),
      message = payload.optString("message"),
    )
  }

  private fun parseUrls(rawValue: Any?): List<String> {
    return when (rawValue) {
      is String -> listOf(rawValue.trim()).filter { it.isNotEmpty() }
      is JSONArray -> buildList {
        for (index in 0 until rawValue.length()) {
          val value = rawValue.optString(index).trim()
          if (value.isNotEmpty()) {
            add(value)
          }
        }
      }
      else -> emptyList()
    }
  }
}
