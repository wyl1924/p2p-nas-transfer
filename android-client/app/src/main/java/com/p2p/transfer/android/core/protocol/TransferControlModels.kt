package com.p2p.transfer.android.core.protocol

data class SecureHelloPayload(
  val algorithm: String,
  val publicKey: String,
)

data class HelloPayload(
  val kind: String = TransferControlKind.HELLO.wireValue,
  val deviceName: String,
  val sentAt: Long,
  val crypto: SecureHelloPayload,
)

data class FileManifestPayload(
  val kind: String = TransferControlKind.FILE_MANIFEST.wireValue,
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val mimeType: String,
  val chunkSize: Int,
  val totalChunks: Int,
  val sha256: String,
)

data class FileResumeRequestPayload(
  val kind: String = TransferControlKind.FILE_RESUME_REQUEST.wireValue,
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val sha256: String,
  val resumeFromChunk: Int,
  val receivedBytes: Long,
)

data class FileResumeAckPayload(
  val kind: String = TransferControlKind.FILE_RESUME_ACK.wireValue,
  val transferId: String,
  val name: String,
  val relativePath: String,
  val size: Long,
  val sha256: String,
  val resumeFromChunk: Int,
  val receivedBytes: Long,
)

data class FileCompletePayload(
  val kind: String = TransferControlKind.FILE_COMPLETE.wireValue,
  val transferId: String,
  val size: Long,
  val sha256: String,
)

data class FileErrorPayload(
  val kind: String = TransferControlKind.FILE_ERROR.wireValue,
  val message: String,
)

data class SharedDirectoryEntryPayload(
  val name: String,
  val relativePath: String,
  val entryType: String,
  val size: Long,
  val mimeType: String,
  val modifiedAt: Long,
)

data class FileListRequestPayload(
  val kind: String = TransferControlKind.FILE_LIST_REQUEST.wireValue,
  val requestId: String,
  val directoryPath: String,
)

data class FileListResponsePayload(
  val kind: String = TransferControlKind.FILE_LIST_RESPONSE.wireValue,
  val requestId: String,
  val directoryPath: String,
  val shareName: String,
  val entries: List<SharedDirectoryEntryPayload>,
  val error: String = "",
)

data class FilePullRequestPayload(
  val kind: String = TransferControlKind.FILE_PULL_REQUEST.wireValue,
  val requestId: String,
  val relativePath: String,
)

data class FilePullResponsePayload(
  val kind: String = TransferControlKind.FILE_PULL_RESPONSE.wireValue,
  val requestId: String,
  val relativePath: String,
  val accepted: Boolean,
  val message: String,
)
