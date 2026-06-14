package com.p2p.transfer.android.core.sharing

import android.content.Context
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class SharedImportItem(
  val id: String,
  val name: String,
  val relativePath: String,
  val mimeType: String,
  val cachedPath: String,
  val createdAtMs: Long,
) {
  val cachedFile: File
    get() = File(cachedPath)
}

data class SharedImportPayload(
  val name: String,
  val relativePath: String,
  val mimeType: String,
  val buffer: ByteArray,
)

class SharedImportStore(context: Context) {
  private val appContext = context.applicationContext
  private val importsDirectory = File(appContext.filesDir, "shared-imports").apply {
    mkdirs()
  }
  private val indexFile = File(importsDirectory, "index.json")

  @Synchronized
  fun saveImports(payloads: List<SharedImportPayload>): List<SharedImportItem> {
    if (payloads.isEmpty()) {
      return emptyList()
    }

    val existing = loadPendingItems().toMutableList()
    val saved = payloads.mapNotNull { payload ->
      val normalizedName = payload.name.trim()
      if (normalizedName.isEmpty()) {
        return@mapNotNull null
      }

      val itemId = UUID.randomUUID().toString()
      val safeName = normalizedName.replace(Regex("[^A-Za-z0-9._-]"), "_")
      val targetFile = File(importsDirectory, "$itemId-$safeName")

      runCatching {
        targetFile.writeBytes(payload.buffer)
        SharedImportItem(
          id = itemId,
          name = normalizedName,
          relativePath = payload.relativePath.ifBlank { normalizedName },
          mimeType = payload.mimeType.ifBlank { "application/octet-stream" },
          cachedPath = targetFile.absolutePath,
          createdAtMs = System.currentTimeMillis(),
        )
      }.getOrNull()
    }

    existing.addAll(0, saved)
    persistPendingItems(existing)
    return saved
  }

  @Synchronized
  fun loadPendingItems(): List<SharedImportItem> {
    if (!indexFile.exists()) {
      return emptyList()
    }

    val items = runCatching {
      val json = JSONArray(indexFile.readText())
      buildList {
        for (index in 0 until json.length()) {
          val item = json.optJSONObject(index) ?: continue
          add(
            SharedImportItem(
              id = item.optString("id"),
              name = item.optString("name"),
              relativePath = item.optString("relativePath"),
              mimeType = item.optString("mimeType"),
              cachedPath = item.optString("cachedPath"),
              createdAtMs = item.optLong("createdAtMs"),
            )
          )
        }
      }
    }.getOrDefault(emptyList())

    val validItems = items.filter { it.cachedFile.exists() }
    if (validItems.size != items.size) {
      persistPendingItems(validItems)
    }
    return validItems
  }

  @Synchronized
  fun removePendingItems(ids: List<String>) {
    if (ids.isEmpty()) {
      return
    }

    val removing = ids.toSet()
    val remaining = loadPendingItems().filter { item ->
      if (!removing.contains(item.id)) {
        return@filter true
      }

      runCatching {
        item.cachedFile.delete()
      }
      false
    }
    persistPendingItems(remaining)
  }

  private fun persistPendingItems(items: List<SharedImportItem>) {
    if (items.isEmpty()) {
      if (indexFile.exists()) {
        indexFile.delete()
      }
      return
    }

    val json = JSONArray()
    items.forEach { item ->
      json.put(
        JSONObject()
          .put("id", item.id)
          .put("name", item.name)
          .put("relativePath", item.relativePath)
          .put("mimeType", item.mimeType)
          .put("cachedPath", item.cachedPath)
          .put("createdAtMs", item.createdAtMs)
      )
    }

    indexFile.writeText(json.toString())
  }
}
