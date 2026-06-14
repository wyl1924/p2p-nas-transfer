package com.p2p.transfer.android.core.transfer

import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferUtilsTest {
  @Test
  fun formatHelpersRenderReadableValues() {
    assertEquals("0 B", TransferUtils.formatBytes(0))
    assertEquals("1.00 KB", TransferUtils.formatBytes(1024))
    assertEquals("5.00 MB", TransferUtils.formatBytes(5L * 1024 * 1024))
    assertEquals("2.00 KB/s", TransferUtils.formatSpeed(2048.0))
    assertEquals("5s", TransferUtils.formatDuration(5.0))
    assertEquals("1m 5s", TransferUtils.formatDuration(65.0))
    assertEquals(3.0, TransferUtils.estimateRemainingSeconds(1024, 4096, 1024.0) ?: -1.0, 0.0)
  }

  @Test
  fun createIncomingTransferInitializesReceivingState() {
    val transfer = TransferUtils.createIncomingTransfer(
      TransferManifest(
        transferId = "t-1",
        name = "photo.png",
        relativePath = "album/photo.png",
        size = 2048,
        mimeType = "image/png",
        chunkSize = 1024,
        totalChunks = 2,
        sha256 = "abc",
      )
    )

    assertEquals("t-1", transfer.id)
    assertEquals("photo.png", transfer.name)
    assertEquals("album/photo.png", transfer.relativePath)
    assertEquals("receiving", transfer.status)
    assertEquals(0L, transfer.receivedBytes)
    assertTrue(transfer.receivedChunks.isEmpty())
  }

  @Test
  fun createTransferHistoryEntryPreservesMimeTypeAndSavedPathMetadata() {
    val entry = TransferUtils.createTransferHistoryEntry(
      id = "history-1",
      name = "archive.zip",
      relativePath = "exports/archive.zip",
      size = 4096,
      mimeType = "application/zip",
      direction = "received",
      verified = true,
      sha256 = "abc",
      completedAtMs = 1_718_236_800_000L,
      savedPath = "/tmp/archive.zip",
      cachedLocally = true,
    )

    assertEquals("application/zip", entry.mimeType)
    assertEquals("received", entry.direction)
    assertEquals("exports/archive.zip", entry.relativePath)
    assertEquals("/tmp/archive.zip", entry.savedPath)
    assertTrue(entry.cachedLocally)
    assertEquals(1_718_236_800_000L, entry.completedAtMs)
  }

  @Test
  fun resumeHelpersIdentifyResumableTransfersAndChunkOffsets() {
    val manifest = TransferManifest(
      transferId = "transfer-1",
      name = "movie.mp4",
      relativePath = "videos/movie.mp4",
      size = 10,
      mimeType = "video/mp4",
      chunkSize = 4,
      totalChunks = 3,
      sha256 = "hash-1",
    )
    val transfer = TransferUtils.createIncomingTransfer(manifest).apply {
      receivedChunks += byteArrayOf(1, 2, 3, 4)
      receivedChunks += byteArrayOf(5, 6, 7)
      receivedBytes = 7
    }

    assertEquals("[\"hash-1\",10,\"videos/movie.mp4\"]", TransferUtils.buildTransferFingerprint(manifest.sha256, manifest.size, manifest.relativePath, manifest.name))
    assertTrue(TransferUtils.canResumeIncomingTransfer(transfer, manifest))
    assertEquals(2, TransferUtils.summarizeReceivedChunks(transfer.receivedChunks, transfer.size).resumeFromChunk)
    assertEquals(7L, TransferUtils.summarizeReceivedChunks(transfer.receivedChunks, transfer.size).receivedBytes)
  }

  @Test
  fun digestBytesReturnsDeterministicSha256() {
    val digest = TransferUtils.digestBytes("hello world".toByteArray(StandardCharsets.UTF_8))

    assertEquals("b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9", digest)
  }

  @Test
  fun createOutgoingTransferComputesMetadataAndHash() {
    val transfer = TransferUtils.createOutgoingTransfer(
      name = "demo.txt",
      buffer = "p2p file transfer".toByteArray(StandardCharsets.UTF_8),
      relativePath = "docs/demo.txt",
      mimeType = "text/plain",
    )

    assertEquals("demo.txt", transfer.name)
    assertEquals("docs/demo.txt", transfer.relativePath)
    assertEquals("text/plain", transfer.mimeType)
    assertEquals(1, transfer.totalChunks)
    assertEquals(64, transfer.sha256.length)
  }

  @Test
  fun mergeChunksReassemblesOriginalPayload() {
    val merged = TransferUtils.mergeChunks(
      listOf(
        "hello ".toByteArray(StandardCharsets.UTF_8),
        "p2p ".toByteArray(StandardCharsets.UTF_8),
        "world".toByteArray(StandardCharsets.UTF_8),
      ),
      expectedSize = 15,
    )

    assertEquals("hello p2p world", String(merged, StandardCharsets.UTF_8))
  }

  @Test
  fun resumeHelpersTreatIdenticalFilesInDifferentFoldersAsDistinctTransfers() {
    val manifest = TransferManifest(
      transferId = "transfer-2",
      name = "report.pdf",
      relativePath = "team-a/report.pdf",
      size = 12,
      mimeType = "application/pdf",
      chunkSize = 4,
      totalChunks = 3,
      sha256 = "hash-2",
    )
    val transfer = TransferUtils.createIncomingTransfer(
      manifest.copy(relativePath = "team-b/report.pdf")
    ).apply {
      receivedChunks += byteArrayOf(1, 2, 3, 4)
      receivedBytes = 4
    }

    assertFalse(TransferUtils.canResumeIncomingTransfer(transfer, manifest))
  }
}
