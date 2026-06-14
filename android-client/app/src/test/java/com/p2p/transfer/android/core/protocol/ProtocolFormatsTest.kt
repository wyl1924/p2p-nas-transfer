package com.p2p.transfer.android.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolFormatsTest {
  @Test
  fun roomInvitePayloadsRoundTripWithNormalizedSignalUrl() {
    val payload = ProtocolFormats.createRoomInvitePayload(
      roomId = "123456",
      signalUrl = "https://example.com/ws",
    )

    val parsed = ProtocolFormats.parseRoomInvitePayload(payload)

    assertEquals("123456", parsed.roomId)
    assertEquals("wss://example.com/ws", parsed.signalUrl)
  }

  @Test
  fun parseRoomInvitePayloadAcceptsRawRoomCodes() {
    val parsed = ProtocolFormats.parseRoomInvitePayload("654321")

    assertEquals("654321", parsed.roomId)
    assertEquals("", parsed.signalUrl)
  }

  @Test
  fun createLanPairingSessionGeneratesStrictFourDigitCodesAndExpiry() {
    val session = ProtocolFormats.createLanPairingSession(
      pairingToken = "abc123",
      pairingCode = "0042",
      ttlMs = 90_000L,
      now = 1_000L,
    )

    assertEquals("abc123", session.pairingToken)
    assertEquals("0042", session.pairingCode)
    assertEquals(91_000L, session.expiresAt)
    assertTrue(ProtocolFormats.isLanPairingSessionExpired(expiresAt = session.expiresAt, now = 91_000L))
  }

  @Test
  fun normalizeTransferRelativePathDropsDotSegmentsAndBackslashes() {
    val path = ProtocolFormats.normalizeTransferRelativePath(
      value = ".\\photos\\..\\trip\\day1\\image.jpg",
      fallbackName = "image.jpg",
    )

    assertEquals("photos/trip/day1/image.jpg", path)
  }

  @Test
  fun discoveryAnnouncementRoundTripsWithSharedWireKeys() {
    val encoded = ProtocolFormats.encodeDiscoveryAnnouncement(
      ProtocolFormats.createDiscoveryAnnouncement(
        peerId = "peer-1",
        deviceName = "Pixel",
        signalPort = 41236,
        pairingToken = "token-123",
        pairingCode = "0042",
        expiresAt = 88_000L,
        announcedAt = 77_000L,
      )
    )

    val parsed = ProtocolFormats.parseDiscoveryAnnouncement(encoded)

    assertEquals("peer-1", parsed.peerId)
    assertEquals("Pixel", parsed.deviceName)
    assertEquals(41236, parsed.signalPort)
    assertEquals("token-123", parsed.pairingToken)
    assertEquals("0042", parsed.pairingCode)
    assertEquals(88_000L, parsed.expiresAt)
    assertEquals(77_000L, parsed.announcedAt)
  }
}
