package com.p2p.transfer.android.core.protocol

import org.json.JSONObject

sealed interface TransferControlMessage {
  data class Hello(val payload: HelloPayload) : TransferControlMessage
  data class FileManifest(val payload: FileManifestPayload) : TransferControlMessage
  data class FileResumeRequest(val payload: FileResumeRequestPayload) : TransferControlMessage
  data class FileResumeAck(val payload: FileResumeAckPayload) : TransferControlMessage
  data class FileComplete(val payload: FileCompletePayload) : TransferControlMessage
  data class FileError(val payload: FileErrorPayload) : TransferControlMessage
  data class Unknown(val kind: String, val payload: JSONObject) : TransferControlMessage
}

object TransferControlJsonCodec {
  fun encodeHelloPayload(payload: HelloPayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("deviceName", payload.deviceName)
      .put("sentAt", payload.sentAt)
      .put(
        "crypto",
        JSONObject()
          .put("algorithm", payload.crypto.algorithm)
          .put("publicKey", payload.crypto.publicKey)
      )
      .toString()
  }

  fun encodeManifestPayload(payload: FileManifestPayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("transferId", payload.transferId)
      .put("name", payload.name)
      .put("relativePath", payload.relativePath)
      .put("size", payload.size)
      .put("mimeType", payload.mimeType)
      .put("chunkSize", payload.chunkSize)
      .put("totalChunks", payload.totalChunks)
      .put("sha256", payload.sha256)
      .toString()
  }

  fun encodeResumeRequestPayload(payload: FileResumeRequestPayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("transferId", payload.transferId)
      .put("name", payload.name)
      .put("relativePath", payload.relativePath)
      .put("size", payload.size)
      .put("sha256", payload.sha256)
      .put("resumeFromChunk", payload.resumeFromChunk)
      .put("receivedBytes", payload.receivedBytes)
      .toString()
  }

  fun encodeResumeAckPayload(payload: FileResumeAckPayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("transferId", payload.transferId)
      .put("name", payload.name)
      .put("relativePath", payload.relativePath)
      .put("size", payload.size)
      .put("sha256", payload.sha256)
      .put("resumeFromChunk", payload.resumeFromChunk)
      .put("receivedBytes", payload.receivedBytes)
      .toString()
  }

  fun encodeFileCompletePayload(payload: FileCompletePayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("transferId", payload.transferId)
      .put("size", payload.size)
      .put("sha256", payload.sha256)
      .toString()
  }

  fun encodeFileErrorPayload(payload: FileErrorPayload): String {
    return JSONObject()
      .put("kind", payload.kind)
      .put("message", payload.message)
      .toString()
  }

  fun decodeMessage(rawMessage: String): TransferControlMessage {
    val payload = JSONObject(rawMessage)
    val kind = payload.optString("kind").trim()

    return when (TransferControlKind.fromWireValue(kind)) {
      TransferControlKind.HELLO -> {
        val crypto = payload.optJSONObject("crypto")
          ?: throw IllegalArgumentException("hello payload.crypto is required")
        TransferControlMessage.Hello(
          HelloPayload(
            deviceName = payload.optString("deviceName"),
            sentAt = payload.optLong("sentAt"),
            crypto = SecureHelloPayload(
              algorithm = crypto.optString("algorithm"),
              publicKey = crypto.optString("publicKey"),
            ),
          )
        )
      }
      TransferControlKind.FILE_MANIFEST -> TransferControlMessage.FileManifest(
        FileManifestPayload(
          transferId = payload.optString("transferId"),
          name = payload.optString("name"),
          relativePath = payload.optString("relativePath"),
          size = payload.optLong("size"),
          mimeType = payload.optString("mimeType"),
          chunkSize = payload.optInt("chunkSize"),
          totalChunks = payload.optInt("totalChunks"),
          sha256 = payload.optString("sha256"),
        )
      )
      TransferControlKind.FILE_RESUME_REQUEST -> TransferControlMessage.FileResumeRequest(
        FileResumeRequestPayload(
          transferId = payload.optString("transferId"),
          name = payload.optString("name"),
          relativePath = payload.optString("relativePath"),
          size = payload.optLong("size"),
          sha256 = payload.optString("sha256"),
          resumeFromChunk = payload.optInt("resumeFromChunk"),
          receivedBytes = payload.optLong("receivedBytes"),
        )
      )
      TransferControlKind.FILE_RESUME_ACK -> TransferControlMessage.FileResumeAck(
        FileResumeAckPayload(
          transferId = payload.optString("transferId"),
          name = payload.optString("name"),
          relativePath = payload.optString("relativePath"),
          size = payload.optLong("size"),
          sha256 = payload.optString("sha256"),
          resumeFromChunk = payload.optInt("resumeFromChunk"),
          receivedBytes = payload.optLong("receivedBytes"),
        )
      )
      TransferControlKind.FILE_COMPLETE -> TransferControlMessage.FileComplete(
        FileCompletePayload(
          transferId = payload.optString("transferId"),
          size = payload.optLong("size"),
          sha256 = payload.optString("sha256"),
        )
      )
      TransferControlKind.FILE_ERROR -> TransferControlMessage.FileError(
        FileErrorPayload(
          message = payload.optString("message"),
        )
      )
      null -> TransferControlMessage.Unknown(kind, payload)
    }
  }
}
