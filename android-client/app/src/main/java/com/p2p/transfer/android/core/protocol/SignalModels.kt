package com.p2p.transfer.android.core.protocol

data class SignalEnvelope<T>(
  val type: String,
  val payload: T,
)

data class IceServer(
  val urls: List<String>,
)

data class CreateRoomPayload(
  val deviceName: String? = null,
)

data class JoinRoomPayload(
  val roomId: String,
)

data class SessionDescriptionPayload(
  val sdp: String,
)

data class IceCandidatePayload(
  val candidate: String,
  val sdpMid: String? = null,
  val sdpMLineIndex: Int? = null,
)

data class RoomCreatedPayload(
  val roomId: String,
  val clientId: String,
  val iceServers: List<IceServer>,
  val expiresAt: Long,
)

data class RoomJoinedPayload(
  val roomId: String,
  val clientId: String,
  val iceServers: List<IceServer>,
  val expiresAt: Long,
)

data class PeerJoinedPayload(
  val roomId: String,
  val peerClientId: String,
)

data class PeerLeftPayload(
  val roomId: String,
  val clientId: String,
  val roomClosed: Boolean,
)

data class ErrorPayload(
  val code: String,
  val message: String,
)

data class HealthResponse(
  val status: String = "ok",
)

data class VersionResponse(
  val version: String = "unknown",
)

data class IceConfigResponse(
  val iceServers: List<IceServer> = emptyList(),
)

object SignalEnvelopes {
  fun <T> create(type: MessageType, payload: T): SignalEnvelope<T> {
    return SignalEnvelope(type = type.wireValue, payload = payload)
  }
}
