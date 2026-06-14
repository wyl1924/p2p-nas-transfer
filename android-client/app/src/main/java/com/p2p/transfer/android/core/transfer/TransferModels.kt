package com.p2p.transfer.android.core.transfer

data class OutgoingTransferDescriptor(
  val id: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val chunkSize: Int,
  val totalChunks: Int,
  val sha256: String,
  val buffer: ByteArray,
  val sourceUri: String = "",
)

data class OutgoingQueueItemSnapshot(
  val id: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
)

data class RemoteDirectoryEntrySnapshot(
  val name: String,
  val relativePath: String,
  val entryType: String,
  val size: Long,
  val mimeType: String,
  val modifiedAt: Long,
)

data class TransferProgressSnapshot(
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val direction: String,
  val status: String,
  val transferredBytes: Long,
  val currentChunk: Int,
  val totalChunks: Int,
  val sha256: String,
  val statusDetail: String = "",
  val speedBytesPerSecond: Double = 0.0,
  val remainingSeconds: Double? = null,
  val resumeFromChunk: Int = 0,
  val resumedBytes: Long = 0,
  val startedAtMs: Long = 0,
  val completedAtMs: Long = 0,
  val error: String = "",
  val verified: Boolean = false,
)

data class IncomingTransferState(
  val id: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val chunkSize: Int,
  val totalChunks: Int,
  val sha256: String,
  var receivedBytes: Long = 0,
  val receivedChunks: MutableList<ByteArray> = mutableListOf(),
  var verified: Boolean = false,
  var status: String = "receiving",
)

data class TransferHistoryEntry(
  val id: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val direction: String,
  val verified: Boolean,
  val sha256: String,
  val savedPath: String,
  val cachedLocally: Boolean,
  val completedAtMs: Long,
  val completedAt: String,
)

data class ReceivedFileSummary(
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val sha256: String,
  val cachedPath: String = "",
  val completedAtMs: Long,
)

data class ReceivedFileArtifact(
  val summary: ReceivedFileSummary,
  val buffer: ByteArray,
)

data class ReceivedChunksSummary(
  val resumeFromChunk: Int,
  val receivedBytes: Long,
)

data class TransferManifest(
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val chunkSize: Int,
  val totalChunks: Int,
  val sha256: String,
)
