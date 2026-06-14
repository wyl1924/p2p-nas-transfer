package com.p2p.transfer.android.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalProbeServiceTest {
  @Test
  fun probeAggregatesHealthVersionAndIceConfigResponses() {
    val snapshot = SignalProbeService.probe(
      signalUrl = "wss://example.com/ws",
      httpGet = { url, _ ->
        when {
          url.endsWith("/health") -> SignalProbeHttpResponse(200, """{"status":"ok"}""")
          url.endsWith("/version") -> SignalProbeHttpResponse(200, """{"version":"v0.2.0"}""")
          else -> SignalProbeHttpResponse(
            200,
            """{"iceServers":[{"urls":["stun:stun1.example.com:3478","stun:stun2.example.com:3478"]}]}""",
          )
        }
      },
    )

    assertTrue(snapshot.reachable)
    assertEquals("https://example.com/health", snapshot.endpoints.health)
    assertEquals("ok", snapshot.health.statusText)
    assertEquals("v0.2.0", snapshot.version.version)
    assertTrue(snapshot.iceConfig.ok)
    assertEquals(2, snapshot.iceConfig.stunUrls.size)
  }

  @Test
  fun probePreservesEndpointFailureDetails() {
    val snapshot = SignalProbeService.probe(
      signalUrl = "ws://127.0.0.1:8080/ws",
      httpGet = { url, _ ->
        when {
          url.endsWith("/health") -> SignalProbeHttpResponse(503, """{"message":"service unavailable"}""")
          url.endsWith("/version") -> SignalProbeHttpResponse(503, "")
          else -> throw IllegalStateException("timeout")
        }
      },
    )

    assertFalse(snapshot.reachable)
    assertEquals("service unavailable", snapshot.health.error)
    assertEquals("HTTP 503", snapshot.version.error)
    assertEquals("timeout", snapshot.iceConfig.error)
  }

  @Test
  fun parseIceConfigAcceptsSingleStringAndArrayUrls() {
    val parsed = SignalProbeService.parseIceConfig(
      org.json.JSONObject(
        """{
          "iceServers": [
            {"urls": "stun:one.example.com:3478"},
            {"urls": ["stun:two.example.com:3478", "stun:three.example.com:3478"]}
          ]
        }"""
      )
    )

    assertEquals(2, parsed.iceServers.size)
    assertEquals(3, SignalProbeService.flattenStunUrls(parsed.iceServers).size)
  }
}
