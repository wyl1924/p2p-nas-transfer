package com.p2p.transfer.android.core.diagnostics

import com.p2p.transfer.android.core.protocol.IceServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionAdvisorTest {
  @Test
  fun analyzeReportsSuccessfulLanRoute() {
    val result = ConnectionAdvisor.analyze(
      ConnectionAdvisorInput(
        secureChannelReady = true,
        connectionDiagnostics = ConnectionDiagnosticsSnapshot(route = "lan_host"),
      )
    )

    assertEquals("success", result.level)
    assertEquals("局域网直连已打通", result.title)
    assertTrue(result.summary.contains("host↔host"))
  }

  @Test
  fun analyzeFlagsUnreachableSignalingBeforePublicP2p() {
    val result = ConnectionAdvisor.analyze(
      ConnectionAdvisorInput(
        connectionType = "p2p",
        signalProbe = SignalProbeSnapshot(
          checkedAt = System.currentTimeMillis(),
          reachable = false,
        ),
      )
    )

    assertEquals("error", result.level)
    assertEquals("信令服务当前不可达", result.title)
    assertTrue(result.recommendations.isNotEmpty())
  }

  @Test
  fun analyzeExplainsHostOnlyPublicCandidatesAfterFailure() {
    val result = ConnectionAdvisor.analyze(
      ConnectionAdvisorInput(
        connectionType = "failed",
        connectionState = "failed",
        activeRoomCode = "123456",
        signalingConnected = true,
        currentIceServers = listOf(IceServer(urls = listOf("stun:stun.l.google.com:19302"))),
        connectionDiagnostics = ConnectionDiagnosticsSnapshot(
          observedLocalCandidateTypes = listOf("host"),
          observedRemoteCandidateTypes = listOf("host"),
        ),
      )
    )

    assertEquals("warning", result.level)
    assertEquals("只观察到 host 候选", result.title)
    assertTrue(result.summary.contains("host"))
  }

  @Test
  fun analyzeExplainsStrictNatStyleFailuresWhenSrflxExists() {
    val result = ConnectionAdvisor.analyze(
      ConnectionAdvisorInput(
        connectionType = "failed",
        iceState = "failed",
        activeRoomCode = "654321",
        signalingConnected = true,
        currentIceServers = listOf(IceServer(urls = listOf("stun:stun.l.google.com:19302"))),
        connectionDiagnostics = ConnectionDiagnosticsSnapshot(
          observedLocalCandidateTypes = listOf("host", "srflx"),
          observedRemoteCandidateTypes = listOf("host", "srflx"),
        ),
      )
    )

    assertEquals("warning", result.level)
    assertEquals("已拿到公网候选，但仍未直连成功", result.title)
    assertTrue(result.summary.contains("srflx"))
  }
}
