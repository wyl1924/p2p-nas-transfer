package com.p2p.transfer.android.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferControlJsonCodecTest {
  @Test
  fun encodeHelloPayloadSerializesCryptoMetadata() {
    val json = TransferControlJsonCodec.encodeHelloPayload(
      HelloPayload(
        deviceName = "Android Test",
        sentAt = 123456789L,
        crypto = SecureHelloPayload(
          algorithm = "ecdh-p256-hkdf-sha256-aes-256-gcm",
          publicKey = "abcd",
        ),
      )
    )

    assertTrue(json.contains("hello"))
    assertTrue(json.contains("Android Test"))
    assertTrue(json.contains("abcd"))
  }

  @Test
  fun decodeMessageParsesManifestPayload() {
    val message = TransferControlJsonCodec.decodeMessage(
      """
      {
        "kind": "file_manifest",
        "transferId": "t-1",
        "name": "archive.zip",
        "relativePath": "folder/archive.zip",
        "size": 1024,
        "mimeType": "application/zip",
        "chunkSize": 65536,
        "totalChunks": 4,
        "sha256": "deadbeef"
      }
      """.trimIndent()
    )

    val payload = (message as TransferControlMessage.FileManifest).payload
    assertEquals("t-1", payload.transferId)
    assertEquals("archive.zip", payload.name)
    assertEquals(4, payload.totalChunks)
  }

  @Test
  fun decodeMessageParsesHelloPayload() {
    val message = TransferControlJsonCodec.decodeMessage(
      """
      {
        "kind": "hello",
        "deviceName": "Peer Device",
        "sentAt": 42,
        "crypto": {
          "algorithm": "ecdh-p256-hkdf-sha256-aes-256-gcm",
          "publicKey": "xyz"
        }
      }
      """.trimIndent()
    )

    val payload = (message as TransferControlMessage.Hello).payload
    assertEquals("Peer Device", payload.deviceName)
    assertEquals("xyz", payload.crypto.publicKey)
  }

  @Test
  fun encodeAndDecodeResumeAckPayloadPreservesResumeOffsets() {
    val json = TransferControlJsonCodec.encodeResumeAckPayload(
      FileResumeAckPayload(
        transferId = "transfer-1",
        name = "demo.bin",
        relativePath = "demo.bin",
        size = 4096,
        sha256 = "hash-1",
        resumeFromChunk = 3,
        receivedBytes = 2048,
      )
    )

    val payload = (TransferControlJsonCodec.decodeMessage(json) as TransferControlMessage.FileResumeAck).payload
    assertEquals("transfer-1", payload.transferId)
    assertEquals(3, payload.resumeFromChunk)
    assertEquals(2048L, payload.receivedBytes)
  }

  @Test
  fun encodeFileErrorPayloadIncludesHumanReadableMessage() {
    val json = TransferControlJsonCodec.encodeFileErrorPayload(
      FileErrorPayload(message = "transfer failed")
    )

    assertTrue(json.contains("transfer failed"))
    assertTrue(json.contains("file_error"))
  }

  @Test
  fun decodeMessageParsesRemoteDirectoryResponse() {
    val message = TransferControlJsonCodec.decodeMessage(
      """
      {
        "kind": "file_list_response",
        "requestId": "dir-1",
        "directoryPath": "videos",
        "shareName": "Movies",
        "entries": [
          {
            "name": "trailers",
            "relativePath": "videos/trailers",
            "entryType": "directory",
            "size": 0,
            "mimeType": "",
            "modifiedAt": 42
          },
          {
            "name": "demo.mp4",
            "relativePath": "videos/demo.mp4",
            "entryType": "file",
            "size": 2048,
            "mimeType": "video/mp4",
            "modifiedAt": 84
          }
        ],
        "error": ""
      }
      """.trimIndent()
    )

    val payload = (message as TransferControlMessage.FileListResponse).payload
    assertEquals("dir-1", payload.requestId)
    assertEquals("Movies", payload.shareName)
    assertEquals(2, payload.entries.size)
    assertEquals("directory", payload.entries.first().entryType)
    assertEquals("video/mp4", payload.entries.last().mimeType)
  }
}
