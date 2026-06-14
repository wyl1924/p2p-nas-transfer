package com.p2p.transfer.android.core.crypto

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureChannelTest {
  @Test
  fun secureChannelsDeriveTheSameSessionAndRoundTripEncryptedChunks() {
    val alice = SecureChannel()
    val bob = SecureChannel()

    val aliceHello = alice.createHelloPayload()
    val bobHello = bob.createHelloPayload()

    alice.acceptHelloPayload(bobHello)
    bob.acceptHelloPayload(aliceHello)

    assertTrue(alice.isReady())
    assertTrue(bob.isReady())

    val encrypted = alice.encryptChunk(
      buffer = "hello p2p".toByteArray(StandardCharsets.UTF_8),
      transferId = "transfer-1",
      chunkIndex = 1,
    )
    val decrypted = bob.decryptChunk(
      buffer = encrypted,
      transferId = "transfer-1",
      expectedChunkIndex = 1,
    )

    assertEquals(1, decrypted.chunkIndex)
    assertArrayEquals("hello p2p".toByteArray(StandardCharsets.UTF_8), decrypted.bytes)
  }

  @Test(expected = IllegalArgumentException::class)
  fun decryptChunkRejectsUnexpectedChunkIndexes() {
    val alice = SecureChannel()
    val bob = SecureChannel()

    alice.acceptHelloPayload(bob.createHelloPayload())
    bob.acceptHelloPayload(alice.createHelloPayload())

    val encrypted = alice.encryptChunk(
      buffer = "hello".toByteArray(StandardCharsets.UTF_8),
      transferId = "transfer-2",
      chunkIndex = 2,
    )

    bob.decryptChunk(
      buffer = encrypted,
      transferId = "transfer-2",
      expectedChunkIndex = 1,
    )
  }

  @Test(expected = javax.crypto.AEADBadTagException::class)
  fun decryptChunkRejectsMetadataChanges() {
    val alice = SecureChannel()
    val bob = SecureChannel()

    alice.acceptHelloPayload(bob.createHelloPayload())
    bob.acceptHelloPayload(alice.createHelloPayload())

    val encrypted = alice.encryptChunk(
      buffer = "hello".toByteArray(StandardCharsets.UTF_8),
      transferId = "transfer-3",
      chunkIndex = 1,
    )

    bob.decryptChunk(
      buffer = encrypted,
      transferId = "transfer-4",
      expectedChunkIndex = 1,
    )
  }
}
