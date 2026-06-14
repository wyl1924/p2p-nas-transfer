package com.p2p.transfer.android.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalJsonCodecTest {
  @Test
  fun encodeCreateRoomBuildsExpectedWireEnvelope() {
    val json = SignalJsonCodec.encodeCreateRoom(CreateRoomPayload(deviceName = "Pixel 9"))

    assertTrue(json.contains("create_room"))
    assertTrue(json.contains("Pixel 9"))
  }

  @Test
  fun decodeServerEventParsesRoomCreatedPayload() {
    val event = SignalJsonCodec.decodeServerEvent(
      """
      {
        "type": "room_created",
        "payload": {
          "roomId": "123456",
          "clientId": "client-a",
          "iceServers": [{"urls": ["stun:stun.l.google.com:19302"]}],
          "expiresAt": 1710000000000
        }
      }
      """.trimIndent()
    )

    val payload = (event as SignalServerEvent.RoomCreated).payload
    assertEquals("123456", payload.roomId)
    assertEquals("client-a", payload.clientId)
    assertEquals(1, payload.iceServers.size)
  }

  @Test
  fun decodeServerEventParsesErrors() {
    val event = SignalJsonCodec.decodeServerEvent(
      """{"type":"error","payload":{"code":"room_not_found","message":"room does not exist"}}"""
    )

    val payload = (event as SignalServerEvent.Error).payload
    assertEquals("room_not_found", payload.code)
    assertEquals("room does not exist", payload.message)
  }
}
