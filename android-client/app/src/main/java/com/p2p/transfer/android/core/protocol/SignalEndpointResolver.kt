package com.p2p.transfer.android.core.protocol

import java.net.URI

data class SignalServiceEndpoints(
  val health: String,
  val version: String,
  val iceConfig: String,
)

object SignalEndpointResolver {
  fun deriveEndpoints(signalUrl: String): SignalServiceEndpoints {
    return SignalServiceEndpoints(
      health = deriveSignalHttpEndpoint(signalUrl, "/health"),
      version = deriveSignalHttpEndpoint(signalUrl, "/version"),
      iceConfig = deriveSignalHttpEndpoint(signalUrl, "/ice-config"),
    )
  }

  fun deriveSignalHttpEndpoint(signalUrl: String, endpointPath: String): String {
    val normalizedSignalUrl = ProtocolFormats.normalizeSignalUrl(signalUrl)
    require(normalizedSignalUrl.isNotEmpty()) { "signalUrl is required" }

    val signalEndpoint = URI(normalizedSignalUrl)
    val scheme = if (signalEndpoint.scheme.equals("wss", ignoreCase = true)) "https" else "http"
    val path = joinPath(deriveBasePath(signalEndpoint.path.orEmpty()), endpointPath)
    val portPart = if (signalEndpoint.port >= 0) ":${signalEndpoint.port}" else ""
    return "$scheme://${signalEndpoint.host}$portPart$path"
  }

  private fun deriveBasePath(pathname: String): String {
    val normalizedPath = trimTrailingSlash(pathname)
    if (normalizedPath.isEmpty() || normalizedPath == "/") {
      return ""
    }

    if (normalizedPath.endsWith("/ws")) {
      return normalizedPath.removeSuffix("/ws")
    }

    return normalizedPath
  }

  private fun joinPath(basePath: String, endpointPath: String): String {
    val normalizedBasePath = trimTrailingSlash(basePath)
    val normalizedEndpointPath = "/${endpointPath.trim().trimStart('/')}"

    if (normalizedBasePath.isEmpty() || normalizedBasePath == "/") {
      return normalizedEndpointPath
    }

    return normalizedBasePath + normalizedEndpointPath
  }

  private fun trimTrailingSlash(value: String): String {
    return if (value.endsWith('/')) value.dropLast(1) else value
  }
}
