package com.p2p.transfer.android.core.pairing

import com.p2p.transfer.android.core.diagnostics.SignalProbeIceConfig
import com.p2p.transfer.android.core.diagnostics.SignalProbeSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingDraftAdvisorTest {
  @Test
  fun analyzeRequestsTargetWhenNoRoomCodeOrInviteExists() {
    val result = PairingDraftAdvisor.analyze()

    assertEquals("等待配对目标", result.title)
    assertTrue(result.summary.contains("房间号"))
  }

  @Test
  fun analyzeFlagsMissingSignalUrlEvenWithRoomCode() {
    val result = PairingDraftAdvisor.analyze(
      PairingDraftInput(
        roomId = "123456",
      )
    )

    assertEquals("warning", result.level)
    assertEquals("还没有可用的信令地址", result.title)
  }

  @Test
  fun analyzeReportsReadyWhenSignalProbeAndIceConfigAreHealthy() {
    val result = PairingDraftAdvisor.analyze(
      PairingDraftInput(
        signalUrl = "wss://example.com/ws",
        roomId = "654321",
        invitePayload = "p2p://join?room=654321&signal=wss%3A%2F%2Fexample.com%2Fws",
        signalProbe = SignalProbeSnapshot(
          checkedAt = System.currentTimeMillis(),
          reachable = true,
          iceConfig = SignalProbeIceConfig(
            ok = true,
            stunUrls = listOf("stun:stun.l.google.com:19302"),
          ),
        ),
      )
    )

    assertEquals("success", result.level)
    assertEquals("配对参数已基本就绪", result.title)
    assertTrue(result.summary.contains("WebRTC"))
  }

  @Test
  fun analyzeFlagsUnreachableSignalWhenDraftOtherwiseLooksUsable() {
    val result = PairingDraftAdvisor.analyze(
      PairingDraftInput(
        signalUrl = "ws://example.com/ws",
        roomId = "654321",
        signalProbe = SignalProbeSnapshot(
          checkedAt = System.currentTimeMillis(),
          reachable = false,
        ),
      )
    )

    assertEquals("warning", result.level)
    assertEquals("配对参数齐了，但信令服务还不可用", result.title)
  }
}
