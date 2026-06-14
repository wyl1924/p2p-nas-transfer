package com.p2p.transfer.android.core.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingInviteResolverTest {
  @Test
  fun resolveUsesCurrentSignalUrlForRawRoomCodes() {
    val resolved = PairingInviteResolver.resolve(
      rawValue = "123456",
      currentSignalUrl = "https://example.com/ws",
    )

    assertEquals("123456", resolved.roomId)
    assertEquals("wss://example.com/ws", resolved.signalUrl)
    assertFalse(resolved.inviteMode)
  }

  @Test
  fun resolveUsesInviteSignalUrlWhenPayloadContainsFullInvite() {
    val resolved = PairingInviteResolver.resolve(
      rawValue = "p2p://join?room=654321&signal=ws%3A%2F%2F10.0.0.7%3A8080%2Fws",
      currentSignalUrl = "ws://127.0.0.1:8080/ws",
    )

    assertEquals("654321", resolved.roomId)
    assertEquals("ws://10.0.0.7:8080/ws", resolved.signalUrl)
    assertTrue(resolved.inviteMode)
  }
}
