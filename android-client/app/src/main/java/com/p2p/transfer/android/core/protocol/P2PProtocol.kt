package com.p2p.transfer.android.core.protocol

object P2PProtocol {
  const val DISCOVERY_MULTICAST_ADDRESS = "239.255.42.99"
  const val DISCOVERY_PORT = 41235
  const val DISCOVERY_ANNOUNCE_INTERVAL_MS = 1_500L
  const val DISCOVERY_PEER_TTL_MS = 5_000L
  const val LAN_SIGNAL_TIMEOUT_MS = 30_000L
  const val LAN_PAIRING_SESSION_TTL_MS = 2 * 60 * 1_000L
  const val DEFAULT_TRANSFER_CHUNK_SIZE = 64 * 1024
  const val ROOM_INVITE_URI_PREFIX = "p2p://join"
  val DEFAULT_STUN_URLS = listOf("stun:stun.l.google.com:19302")
}

enum class MessageType(val wireValue: String) {
  CREATE_ROOM("create_room"),
  ROOM_CREATED("room_created"),
  JOIN_ROOM("join_room"),
  ROOM_JOINED("room_joined"),
  PEER_JOINED("peer_joined"),
  OFFER("offer"),
  ANSWER("answer"),
  ICE_CANDIDATE("ice_candidate"),
  PEER_LEFT("peer_left"),
  ERROR("error"),
  PING("ping"),
  PONG("pong");

  companion object {
    private val byWireValue = entries.associateBy { it.wireValue }

    fun fromWireValue(value: String): MessageType? = byWireValue[value]
  }
}

enum class RemoteConnectionType(val wireValue: String) {
  LAN("lan"),
  P2P("p2p"),
  FAILED("failed")
}

enum class TransferControlKind(val wireValue: String) {
  HELLO("hello"),
  FILE_MANIFEST("file_manifest"),
  FILE_RESUME_REQUEST("file_resume_request"),
  FILE_RESUME_ACK("file_resume_ack"),
  FILE_COMPLETE("file_complete"),
  FILE_ERROR("file_error"),
  FILE_LIST_REQUEST("file_list_request"),
  FILE_LIST_RESPONSE("file_list_response"),
  FILE_PULL_REQUEST("file_pull_request"),
  FILE_PULL_RESPONSE("file_pull_response");

  companion object {
    private val byWireValue = entries.associateBy { it.wireValue }

    fun fromWireValue(value: String): TransferControlKind? = byWireValue[value]
  }
}
