package com.p2p.transfer.android.core.protocol

import org.junit.Assert.assertEquals
import org.junit.Test

class SignalEndpointResolverTest {
  @Test
  fun deriveSignalHttpEndpointMapsWebSocketUrlsToSiblingRestEndpoints() {
    assertEquals(
      "http://127.0.0.1:8080/health",
      SignalEndpointResolver.deriveSignalHttpEndpoint("ws://127.0.0.1:8080/ws", "/health"),
    )
    assertEquals(
      "https://example.com/api/version",
      SignalEndpointResolver.deriveSignalHttpEndpoint("wss://example.com/api/ws", "/version"),
    )
    assertEquals(
      "http://localhost:18080/ice-config",
      SignalEndpointResolver.deriveSignalHttpEndpoint("http://localhost:18080/ws", "/ice-config"),
    )
  }
}
