package com.p2p.transfer.android.core.diagnostics

import com.p2p.transfer.android.core.protocol.IceConfigResponse
import com.p2p.transfer.android.core.protocol.IceServer
import com.p2p.transfer.android.core.protocol.ProtocolFormats
import com.p2p.transfer.android.core.protocol.SignalEndpointResolver
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

data class SignalProbeHttpResponse(
  val status: Int,
  val body: String,
) {
  val ok: Boolean
    get() = status in 200..299
}

object SignalProbeService {
  fun probe(
    signalUrl: String,
    timeoutMs: Int = 5_000,
    httpGet: (url: String, timeoutMs: Int) -> SignalProbeHttpResponse = ::defaultHttpGet,
  ): SignalProbeSnapshot {
    require(timeoutMs > 0) { "timeoutMs must be a positive number" }

    val normalizedSignalUrl = ProtocolFormats.normalizeSignalUrl(signalUrl)
    require(normalizedSignalUrl.isNotBlank()) { "signalUrl is required" }

    val endpoints = SignalEndpointResolver.deriveEndpoints(normalizedSignalUrl)
    val health = probeJsonEndpoint(endpoints.health, timeoutMs, httpGet)
    val version = probeJsonEndpoint(endpoints.version, timeoutMs, httpGet)
    val iceConfig = probeJsonEndpoint(endpoints.iceConfig, timeoutMs, httpGet)
    val parsedIceConfig = parseIceConfig(iceConfig.payload)
    val stunUrls = flattenStunUrls(parsedIceConfig.iceServers)

    return SignalProbeSnapshot(
      checkedAt = System.currentTimeMillis(),
      checkedSignalUrl = normalizedSignalUrl,
      reachable = health.ok || version.ok || iceConfig.ok,
      endpoints = SignalProbeEndpoints(
        health = endpoints.health,
        version = endpoints.version,
        iceConfig = endpoints.iceConfig,
      ),
      health = SignalProbeHealthStatus(
        ok = health.ok,
        status = health.status,
        statusText = if (health.ok) health.payload?.optString("status").orEmpty().ifBlank { "ok" } else "",
        error = health.error,
      ),
      version = SignalProbeVersionStatus(
        ok = version.ok,
        status = version.status,
        version = if (version.ok) version.payload?.optString("version").orEmpty().ifBlank { "unknown" } else "",
        error = version.error,
      ),
      iceConfig = SignalProbeIceConfig(
        ok = iceConfig.ok,
        status = iceConfig.status,
        iceServers = parsedIceConfig.iceServers,
        stunUrls = stunUrls,
        error = iceConfig.error,
      ),
    )
  }

  fun parseIceConfig(payload: JSONObject?): IceConfigResponse {
    if (payload == null) {
      return IceConfigResponse()
    }

    val iceServersJson = payload.optJSONArray("iceServers") ?: JSONArray()
    val iceServers = buildList {
      for (index in 0 until iceServersJson.length()) {
        val server = iceServersJson.optJSONObject(index) ?: continue
        add(IceServer(urls = parseIceServerUrls(server.opt("urls"))))
      }
    }

    return IceConfigResponse(iceServers = iceServers)
  }

  fun flattenStunUrls(iceServers: List<IceServer>): List<String> {
    return iceServers
      .flatMap { it.urls }
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
  }

  private fun parseIceServerUrls(rawValue: Any?): List<String> {
    return when (rawValue) {
      is String -> listOf(rawValue)
      is JSONArray -> buildList {
        for (index in 0 until rawValue.length()) {
          val value = rawValue.optString(index).trim()
          if (value.isNotEmpty()) {
            add(value)
          }
        }
      }
      else -> emptyList()
    }
  }

  private fun probeJsonEndpoint(
    url: String,
    timeoutMs: Int,
    httpGet: (url: String, timeoutMs: Int) -> SignalProbeHttpResponse,
  ): JsonEndpointProbeResult {
    return try {
      val response = httpGet(url, timeoutMs)
      val payload = parseJsonSafely(response.body)
      if (!response.ok) {
        JsonEndpointProbeResult(
          ok = false,
          status = response.status,
          error = payload?.optString("message").orEmpty().ifBlank { "HTTP ${response.status}" },
          payload = payload,
        )
      } else {
        JsonEndpointProbeResult(
          ok = true,
          status = response.status,
          payload = payload ?: JSONObject(),
        )
      }
    } catch (error: Exception) {
      JsonEndpointProbeResult(
        ok = false,
        status = 0,
        error = error.message ?: "请求失败",
      )
    }
  }

  private fun parseJsonSafely(body: String): JSONObject? {
    val normalized = body.trim()
    if (normalized.isEmpty()) {
      return null
    }

    return try {
      JSONObject(normalized)
    } catch (_: Exception) {
      null
    }
  }

  private fun defaultHttpGet(url: String, timeoutMs: Int): SignalProbeHttpResponse {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
      requestMethod = "GET"
      connectTimeout = timeoutMs
      readTimeout = timeoutMs
      doInput = true
      useCaches = false
      setRequestProperty("Accept", "application/json")
    }

    return try {
      val status = connection.responseCode
      val stream = if (status in 200..299) connection.inputStream else connection.errorStream
      val body = stream?.use { input ->
        BufferedReader(InputStreamReader(input)).readText()
      }.orEmpty()

      SignalProbeHttpResponse(
        status = status,
        body = body,
      )
    } finally {
      connection.disconnect()
    }
  }

  private data class JsonEndpointProbeResult(
    val ok: Boolean,
    val status: Int,
    val error: String = "",
    val payload: JSONObject? = null,
  )
}
