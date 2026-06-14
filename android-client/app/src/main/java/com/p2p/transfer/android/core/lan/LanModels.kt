package com.p2p.transfer.android.core.lan

data class LanDiscoveredPeer(
  val peerId: String,
  val deviceName: String,
  val signalPort: Int,
  val pairingToken: String,
  val pairingCode: String,
  val expiresAt: Long,
  val address: String,
  val lastSeenAt: Long,
)

data class LanReceiverState(
  val active: Boolean = false,
  val signalPort: Int? = null,
  val pairingCode: String = "----",
  val expiresAt: Long = 0,
)

data class LanOfferPayload(
  val requestId: String,
  val type: String,
  val sdp: String,
  val fromPeerId: String,
  val fromDeviceName: String,
)

data class LanOfferRequest(
  val requestId: String,
  val offer: LanOfferPayload,
  val remoteAddress: String,
)

data class LanErrorResponse(
  val statusCode: Int,
  val error: String,
  val message: String,
)

class LanSignalRequestException(
  val response: LanErrorResponse,
) : IllegalStateException(response.message)
