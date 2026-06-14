package com.p2p.transfer.android.core.pairing

import com.p2p.transfer.android.core.protocol.ProtocolFormats

data class JoinTarget(
  val roomId: String,
  val signalUrl: String,
  val inviteMode: Boolean,
)

object PairingInviteResolver {
  fun resolve(rawValue: String?, currentSignalUrl: String?): JoinTarget {
    val raw = rawValue.orEmpty().trim()
    val normalizedSignalUrl = ProtocolFormats.normalizeSignalUrl(currentSignalUrl)

    if (raw.isEmpty()) {
      return JoinTarget(
        roomId = "",
        signalUrl = normalizedSignalUrl,
        inviteMode = false,
      )
    }

    if (ProtocolFormats.isValidRoomCode(raw)) {
      return JoinTarget(
        roomId = ProtocolFormats.normalizeRoomCode(raw),
        signalUrl = normalizedSignalUrl,
        inviteMode = false,
      )
    }

    val invite = ProtocolFormats.parseRoomInvitePayload(raw)
    return JoinTarget(
      roomId = invite.roomId,
      signalUrl = ProtocolFormats.normalizeSignalUrl(invite.signalUrl.ifEmpty { normalizedSignalUrl }),
      inviteMode = true,
    )
  }
}
