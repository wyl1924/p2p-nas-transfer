package com.p2p.transfer.android.core.transfer

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

private const val TRANSFER_RUNTIME_PREFS = "p2p.transfer.runtime"
private const val KEY_OUTGOING_QUEUE = "outgoing_queue"
private const val KEY_TRANSFER_HISTORY = "transfer_history"
private const val KEY_LATEST_RECEIVED = "latest_received"
private const val KEY_INCOMING_TRANSFER = "incoming_transfer"
private const val MAX_HISTORY_ENTRIES = 20

class TransferRuntimeStore(
  context: Context,
) {
  private val appContext = context.applicationContext
  private val preferences = appContext.getSharedPreferences(TRANSFER_RUNTIME_PREFS, Context.MODE_PRIVATE)

  fun persistOutgoingQueue(descriptors: List<OutgoingTransferDescriptor>) {
    val serialized = JSONArray()
    descriptors.forEach { descriptor ->
      if (descriptor.sourceUri.isBlank()) {
        return@forEach
      }
      serialized.put(
        JSONObject()
          .put("id", descriptor.id)
          .put("name", descriptor.name)
          .put("relativePath", descriptor.relativePath)
          .put("mimeType", descriptor.mimeType)
          .put("sourceUri", descriptor.sourceUri)
          .put("updatedAt", System.currentTimeMillis())
      )
    }

    preferences.edit().apply {
      if (serialized.length() == 0) {
        remove(KEY_OUTGOING_QUEUE)
      } else {
        putString(KEY_OUTGOING_QUEUE, serialized.toString())
      }
    }.apply()
  }

  fun loadOutgoingQueue(): List<OutgoingTransferDescriptor> {
    val raw = preferences.getString(KEY_OUTGOING_QUEUE, "").orEmpty().trim()
    if (raw.isEmpty()) {
      return emptyList()
    }

    return runCatching {
      val parsed = JSONArray(raw)
      buildList {
        repeat(parsed.length()) { index ->
          val payload = parsed.optJSONObject(index) ?: return@repeat
          val descriptor = restoreOutgoingDescriptor(payload) ?: return@repeat
          add(descriptor)
        }
      }
    }.getOrDefault(emptyList())
  }

  fun persistTransferHistory(entries: List<TransferHistoryEntry>) {
    val serialized = JSONArray()
    entries.take(MAX_HISTORY_ENTRIES).forEach { entry ->
      serialized.put(
        JSONObject()
          .put("id", entry.id)
          .put("name", entry.name)
          .put("relativePath", entry.relativePath)
          .put("size", entry.size)
          .put("mimeType", entry.mimeType)
          .put("direction", entry.direction)
          .put("verified", entry.verified)
          .put("sha256", entry.sha256)
          .put("savedPath", entry.savedPath)
          .put("cachedLocally", entry.cachedLocally)
          .put("completedAtMs", entry.completedAtMs)
          .put("completedAt", entry.completedAt)
      )
    }

    preferences.edit().apply {
      if (serialized.length() == 0) {
        remove(KEY_TRANSFER_HISTORY)
      } else {
        putString(KEY_TRANSFER_HISTORY, serialized.toString())
      }
    }.apply()
  }

  fun loadTransferHistory(): List<TransferHistoryEntry> {
    val raw = preferences.getString(KEY_TRANSFER_HISTORY, "").orEmpty().trim()
    if (raw.isEmpty()) {
      return emptyList()
    }

    return runCatching {
      val parsed = JSONArray(raw)
      buildList {
        repeat(parsed.length()) { index ->
          val payload = parsed.optJSONObject(index) ?: return@repeat
          val id = payload.optString("id").trim()
          val name = payload.optString("name").trim()
          if (id.isEmpty() || name.isEmpty()) {
            return@repeat
          }
          add(
            TransferHistoryEntry(
              id = id,
              name = name,
              relativePath = payload.optString("relativePath").ifBlank { name },
              size = payload.optLong("size"),
              mimeType = payload.optString("mimeType").ifBlank { "application/octet-stream" },
              direction = payload.optString("direction").ifBlank { "received" },
              verified = payload.optBoolean("verified"),
              sha256 = payload.optString("sha256"),
              savedPath = payload.optString("savedPath"),
              cachedLocally = payload.optBoolean("cachedLocally"),
              completedAtMs = payload.optLong("completedAtMs"),
              completedAt = payload.optString("completedAt"),
            )
          )
        }
      }.take(MAX_HISTORY_ENTRIES)
    }.getOrDefault(emptyList())
  }

  fun persistLatestReceivedFile(summary: ReceivedFileSummary?) {
    preferences.edit().apply {
      if (summary == null) {
        remove(KEY_LATEST_RECEIVED)
      } else {
        putString(
          KEY_LATEST_RECEIVED,
          JSONObject()
            .put("transferId", summary.transferId)
            .put("name", summary.name)
            .put("relativePath", summary.relativePath)
            .put("size", summary.size)
            .put("mimeType", summary.mimeType)
            .put("sha256", summary.sha256)
            .put("cachedPath", summary.cachedPath)
            .put("completedAtMs", summary.completedAtMs)
            .toString()
        )
      }
    }.apply()
  }

  fun loadLatestReceivedFile(): ReceivedFileSummary? {
    val raw = preferences.getString(KEY_LATEST_RECEIVED, "").orEmpty().trim()
    if (raw.isEmpty()) {
      return null
    }

    return runCatching {
      val payload = JSONObject(raw)
      val cachedPath = payload.optString("cachedPath").trim()
      if (cachedPath.isEmpty() || !File(cachedPath).exists()) {
        clearLatestReceivedFile()
        return@runCatching null
      }

      val transferId = payload.optString("transferId").trim()
      val name = payload.optString("name").trim()
      if (transferId.isEmpty() || name.isEmpty()) {
        clearLatestReceivedFile()
        return@runCatching null
      }

      ReceivedFileSummary(
        transferId = transferId,
        name = name,
        relativePath = payload.optString("relativePath").ifBlank { name },
        size = payload.optLong("size"),
        mimeType = payload.optString("mimeType").ifBlank { "application/octet-stream" },
        sha256 = payload.optString("sha256"),
        cachedPath = cachedPath,
        completedAtMs = payload.optLong("completedAtMs"),
      )
    }.getOrNull()
  }

  fun clearLatestReceivedFile() {
    preferences.edit().remove(KEY_LATEST_RECEIVED).apply()
  }

  fun persistIncomingTransferSnapshot(state: IncomingTransferState) {
    val partialFile = incomingPartialFile(state.id)
    partialFile.parentFile?.mkdirs()
    partialFile.writeBytes(TransferUtils.mergeChunks(state.receivedChunks, state.receivedBytes))
    preferences.edit().putString(
      KEY_INCOMING_TRANSFER,
      JSONObject()
        .put("id", state.id)
        .put("name", state.name)
        .put("relativePath", state.relativePath)
        .put("size", state.size)
        .put("mimeType", state.mimeType)
        .put("chunkSize", state.chunkSize)
        .put("totalChunks", state.totalChunks)
        .put("sha256", state.sha256)
        .put("receivedBytes", state.receivedBytes)
        .put("receivedChunkCount", state.receivedChunks.size)
        .put("partialPath", partialFile.absolutePath)
        .toString()
    ).apply()
  }

  fun appendIncomingChunk(state: IncomingTransferState, chunk: ByteArray) {
    val payload = currentIncomingTransferPayload()
    if (payload == null || payload.optString("id") != state.id) {
      persistIncomingTransferSnapshot(state)
      return
    }

    val partialPath = payload.optString("partialPath").trim()
    val partialFile = if (partialPath.isNotEmpty()) File(partialPath) else incomingPartialFile(state.id)
    partialFile.parentFile?.mkdirs()
    FileOutputStream(partialFile, true).use { stream ->
      stream.write(chunk)
      stream.flush()
    }

    payload
      .put("receivedBytes", state.receivedBytes)
      .put("receivedChunkCount", state.receivedChunks.size)
      .put("partialPath", partialFile.absolutePath)

    preferences.edit().putString(KEY_INCOMING_TRANSFER, payload.toString()).apply()
  }

  fun loadIncomingTransfer(manifest: TransferManifest): IncomingTransferState? {
    val payload = currentIncomingTransferPayload() ?: return null

    val id = payload.optString("id").trim()
    val name = payload.optString("name").trim()
    val relativePath = payload.optString("relativePath").ifBlank { name }
    val partialPath = payload.optString("partialPath").trim()
    val partialFile = if (partialPath.isNotEmpty()) File(partialPath) else null

    val normalizedManifestPath = manifest.relativePath.ifBlank { manifest.name }
    val matches = id == manifest.transferId &&
      name == manifest.name &&
      relativePath == normalizedManifestPath &&
      payload.optLong("size") == manifest.size &&
      payload.optString("sha256") == manifest.sha256 &&
      payload.optInt("chunkSize") == manifest.chunkSize &&
      payload.optInt("totalChunks") == manifest.totalChunks &&
      partialFile?.exists() == true

    if (!matches) {
      return null
    }

    val bytes = runCatching { partialFile.readBytes() }.getOrElse {
      clearIncomingTransfer()
      return null
    }

    val chunks = splitIncomingChunks(bytes, manifest.chunkSize)
    val receivedBytes = minOf(bytes.size.toLong(), manifest.size)
    if (chunks.isEmpty() || receivedBytes <= 0L || receivedBytes >= manifest.size) {
      clearIncomingTransfer()
      return null
    }

    return TransferUtils.createIncomingTransfer(manifest).apply {
      this.receivedBytes = receivedBytes
      this.receivedChunks += chunks
      this.status = "negotiating"
    }
  }

  fun clearIncomingTransfer() {
    currentIncomingTransferPayload()?.optString("partialPath")?.takeIf { it.isNotBlank() }?.let { path ->
      runCatching { File(path).delete() }
    }
    preferences.edit().remove(KEY_INCOMING_TRANSFER).apply()
  }

  private fun restoreOutgoingDescriptor(payload: JSONObject): OutgoingTransferDescriptor? {
    val name = payload.optString("name").trim()
    val sourceUri = payload.optString("sourceUri").trim()
    if (name.isEmpty() || sourceUri.isEmpty()) {
      return null
    }

    val restoredBuffer = appContext.contentResolver.openInputStream(Uri.parse(sourceUri))?.use { input ->
      input.readBytes()
    } ?: return null

    val descriptor = TransferUtils.createOutgoingTransfer(
      name = name,
      buffer = restoredBuffer,
      relativePath = payload.optString("relativePath").ifBlank { name },
      mimeType = payload.optString("mimeType").ifBlank { "application/octet-stream" },
      sourceUri = sourceUri,
    )

    return descriptor.copy(
      id = payload.optString("id").ifBlank { descriptor.id }
    )
  }

  private fun currentIncomingTransferPayload(): JSONObject? {
    val raw = preferences.getString(KEY_INCOMING_TRANSFER, "").orEmpty().trim()
    if (raw.isEmpty()) {
      return null
    }
    return runCatching { JSONObject(raw) }.getOrNull()
  }

  private fun incomingPartialFile(transferId: String): File {
    val directory = File(appContext.filesDir, "incoming-partials")
    if (!directory.exists()) {
      directory.mkdirs()
    }
    return File(directory, "$transferId.partial")
  }

  private fun splitIncomingChunks(buffer: ByteArray, chunkSize: Int): List<ByteArray> {
    if (buffer.isEmpty() || chunkSize <= 0) {
      return emptyList()
    }

    val chunks = mutableListOf<ByteArray>()
    var offset = 0
    while (offset < buffer.size) {
      val end = minOf(offset + chunkSize, buffer.size)
      chunks += buffer.copyOfRange(offset, end)
      offset = end
    }
    return chunks
  }
}
