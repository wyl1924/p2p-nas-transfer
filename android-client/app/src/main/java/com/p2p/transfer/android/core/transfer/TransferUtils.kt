package com.p2p.transfer.android.core.transfer

import com.p2p.transfer.android.core.protocol.P2PProtocol
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max

object TransferUtils {
  fun createOutgoingTransfer(
    name: String,
    buffer: ByteArray,
    relativePath: String? = null,
    mimeType: String = "application/octet-stream",
    size: Long = buffer.size.toLong(),
    sourceUri: String = "",
  ): OutgoingTransferDescriptor {
    val normalizedName = name.trim()
    require(normalizedName.isNotEmpty()) { "name is required" }

    val normalizedRelativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, normalizedName)
    val normalizedSize = if (size > 0) size else buffer.size.toLong()
    val totalChunks = ceil(normalizedSize.toDouble() / P2PProtocol.DEFAULT_TRANSFER_CHUNK_SIZE.toDouble()).toInt()

    return OutgoingTransferDescriptor(
      id = UUID.randomUUID().toString(),
      name = normalizedName,
      relativePath = normalizedRelativePath,
      size = normalizedSize,
      mimeType = mimeType.ifBlank { "application/octet-stream" },
      chunkSize = P2PProtocol.DEFAULT_TRANSFER_CHUNK_SIZE,
      totalChunks = totalChunks,
      sha256 = digestBytes(buffer),
      buffer = buffer.copyOf(),
      sourceUri = sourceUri,
    )
  }

  fun digestBytes(buffer: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(buffer)
    return digest.joinToString(separator = "") { byte -> "%02x".format(byte.toInt() and 0xFF) }
  }

  fun formatBytes(bytes: Long): String {
    if (bytes <= 0) {
      return "0 B"
    }

    val units = listOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0

    while (value >= 1024 && unitIndex < units.lastIndex) {
      value /= 1024
      unitIndex += 1
    }

    val digits = when {
      unitIndex == 0 -> 0
      value >= 100 -> 0
      value >= 10 -> 1
      else -> 2
    }

    return String.format(Locale.US, "%.${digits}f %s", value, units[unitIndex])
  }

  fun formatSpeed(bytesPerSecond: Double): String {
    if (bytesPerSecond <= 0 || bytesPerSecond.isNaN()) {
      return "0 B/s"
    }

    return "${formatBytes(bytesPerSecond.toLong())}/s"
  }

  fun estimateRemainingSeconds(bytesTransferred: Long, totalBytes: Long, bytesPerSecond: Double): Double? {
    if (bytesPerSecond <= 0 || bytesPerSecond.isNaN()) {
      return null
    }

    val remainingBytes = max(0L, totalBytes - bytesTransferred)
    return remainingBytes / bytesPerSecond
  }

  fun formatDuration(seconds: Double?): String {
    if (seconds == null || seconds.isNaN() || seconds < 0) {
      return "--"
    }

    val rounded = ceil(seconds).toLong()
    val hours = rounded / 3600
    val minutes = (rounded % 3600) / 60
    val secs = rounded % 60

    return when {
      hours > 0 -> "${hours}h ${minutes}m"
      minutes > 0 -> "${minutes}m ${secs}s"
      else -> "${secs}s"
    }
  }

  fun buildTransferFingerprint(sha256: String?, size: Long, relativePath: String?, name: String?): String {
    val normalizedPath = ProtocolFormats.normalizeTransferRelativePath(relativePath, name.orEmpty())
    return "[\"${escapeJsonString(sha256.orEmpty())}\",$size,\"${escapeJsonString(normalizedPath)}\"]"
  }

  fun canResumeIncomingTransfer(existingTransfer: IncomingTransferState?, manifest: TransferManifest?): Boolean {
    if (existingTransfer == null || manifest == null) {
      return false
    }

    if (existingTransfer.receivedChunks.isEmpty()) {
      return false
    }

    return existingTransfer.name == manifest.name &&
      ProtocolFormats.normalizeTransferRelativePath(existingTransfer.relativePath, existingTransfer.name) ==
      ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, manifest.name) &&
      existingTransfer.size == manifest.size &&
      existingTransfer.sha256 == manifest.sha256 &&
      existingTransfer.receivedBytes > 0 &&
      existingTransfer.receivedBytes < existingTransfer.size
  }

  fun summarizeReceivedChunks(receivedChunks: List<ByteArray>, totalSize: Long = 0): ReceivedChunksSummary {
    val receivedBytes = receivedChunks.sumOf { it.size.toLong() }
    return ReceivedChunksSummary(
      resumeFromChunk = receivedChunks.size,
      receivedBytes = if (totalSize > 0) minOf(receivedBytes, totalSize) else receivedBytes,
    )
  }

  fun createIncomingTransfer(manifest: TransferManifest): IncomingTransferState {
    return IncomingTransferState(
      id = manifest.transferId,
      name = manifest.name,
      relativePath = ProtocolFormats.normalizeTransferRelativePath(manifest.relativePath, manifest.name),
      size = manifest.size,
      mimeType = manifest.mimeType,
      chunkSize = manifest.chunkSize,
      totalChunks = manifest.totalChunks,
      sha256 = manifest.sha256,
    )
  }

  fun createTransferHistoryEntry(
    id: String,
    name: String,
    relativePath: String,
    size: Long,
    mimeType: String,
    direction: String,
    verified: Boolean,
    sha256: String,
    completedAtMs: Long = System.currentTimeMillis(),
    savedPath: String = "",
    cachedLocally: Boolean = false,
    completedAt: String = Instant.ofEpochMilli(completedAtMs).toString(),
  ): TransferHistoryEntry {
    return TransferHistoryEntry(
      id = id,
      name = name,
      relativePath = ProtocolFormats.normalizeTransferRelativePath(relativePath, name),
      size = size,
      mimeType = mimeType.ifBlank { "application/octet-stream" },
      direction = direction,
      verified = verified,
      sha256 = sha256,
      savedPath = savedPath,
      cachedLocally = cachedLocally,
      completedAtMs = completedAtMs,
      completedAt = completedAt,
    )
  }

  fun mergeChunks(chunks: List<ByteArray>, expectedSize: Long = 0): ByteArray {
    val initialSize = when {
      expectedSize > Int.MAX_VALUE -> Int.MAX_VALUE
      expectedSize > 0 -> expectedSize.toInt()
      else -> chunks.sumOf { it.size }
    }
    val output = ByteArrayOutputStream(initialSize)
    chunks.forEach { chunk ->
      output.write(chunk)
    }
    return output.toByteArray()
  }

  private fun escapeJsonString(value: String): String {
    return buildString(value.length) {
      value.forEach { character ->
        when (character) {
          '\\' -> append("\\\\")
          '"' -> append("\\\"")
          '\n' -> append("\\n")
          '\r' -> append("\\r")
          '\t' -> append("\\t")
          else -> append(character)
        }
      }
    }
  }
}
