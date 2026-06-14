package com.p2p.transfer.android.core.diagnostics

import com.p2p.transfer.android.core.protocol.IceServer

data class SignalProbeIceConfig(
  val ok: Boolean = false,
  val status: Int = 0,
  val iceServers: List<IceServer> = emptyList(),
  val stunUrls: List<String> = emptyList(),
  val error: String = "",
)

data class SignalProbeEndpoints(
  val health: String = "",
  val version: String = "",
  val iceConfig: String = "",
)

data class SignalProbeHealthStatus(
  val ok: Boolean = false,
  val status: Int = 0,
  val statusText: String = "",
  val error: String = "",
)

data class SignalProbeVersionStatus(
  val ok: Boolean = false,
  val status: Int = 0,
  val version: String = "",
  val error: String = "",
)

data class SignalProbeSnapshot(
  val checking: Boolean = false,
  val checkedAt: Long = 0,
  val checkedSignalUrl: String = "",
  val reachable: Boolean = false,
  val endpoints: SignalProbeEndpoints = SignalProbeEndpoints(),
  val health: SignalProbeHealthStatus = SignalProbeHealthStatus(),
  val version: SignalProbeVersionStatus = SignalProbeVersionStatus(),
  val iceConfig: SignalProbeIceConfig = SignalProbeIceConfig(),
)

data class ConnectionDiagnosticsSnapshot(
  val route: String = "unknown",
  val localCandidateType: String = "",
  val remoteCandidateType: String = "",
  val observedLocalCandidateTypes: List<String> = emptyList(),
  val observedRemoteCandidateTypes: List<String> = emptyList(),
)

data class ConnectionAdvisorInput(
  val connectionType: String = "idle",
  val connectionState: String = "idle",
  val iceState: String = "new",
  val channelReady: Boolean = false,
  val secureChannelReady: Boolean = false,
  val signalingConnected: Boolean = false,
  val activeRoomCode: String = "",
  val activeRoomExpired: Boolean = false,
  val currentIceServers: List<IceServer> = emptyList(),
  val connectionDiagnostics: ConnectionDiagnosticsSnapshot = ConnectionDiagnosticsSnapshot(),
  val signalProbe: SignalProbeSnapshot = SignalProbeSnapshot(),
)

data class ConnectionAdvisorResult(
  val level: String = "neutral",
  val title: String = "准备就绪",
  val summary: String = "先选择局域网设备，或创建一个公网房间开始直连。",
  val recommendations: List<String> = emptyList(),
)

object ConnectionAdvisor {
  fun analyze(input: ConnectionAdvisorInput = ConnectionAdvisorInput()): ConnectionAdvisorResult {
    val recommendations = mutableListOf<String>()

    val observedLocalCandidateTypes = normalizeCandidateTypes(
      input.connectionDiagnostics.observedLocalCandidateTypes + input.connectionDiagnostics.localCandidateType
    )
    val observedRemoteCandidateTypes = normalizeCandidateTypes(
      input.connectionDiagnostics.observedRemoteCandidateTypes + input.connectionDiagnostics.remoteCandidateType
    )
    val observedCandidateTypes = normalizeCandidateTypes(observedLocalCandidateTypes + observedRemoteCandidateTypes)

    val signalReachable = input.signalProbe.checkedAt > 0 && input.signalProbe.reachable
    val signalChecked = input.signalProbe.checkedAt > 0
    val signalFailed = signalChecked && !input.signalProbe.reachable
    val signalIceConfigOk = input.signalProbe.iceConfig.ok
    val stunUrls = (flattenIceServerUrls(input.currentIceServers) + input.signalProbe.iceConfig.stunUrls).distinct()
    val hasStunConfig = stunUrls.isNotEmpty()
    val observedSrflx = hasCandidateType(observedCandidateTypes, listOf("srflx", "prflx"))
    val observedRelay = hasCandidateType(observedCandidateTypes, listOf("relay"))
    val observedOnlyHost = observedCandidateTypes.isNotEmpty() && !observedSrflx && !observedRelay
    val failed = input.connectionType == "failed" || input.connectionState == "failed" || input.iceState == "failed"

    if (input.connectionDiagnostics.route == "lan_host" && input.secureChannelReady) {
      pushRecommendation(recommendations, "现在可以直接发送单文件、多文件或整个文件夹。")
      pushRecommendation(recommendations, "如果速度异常，优先排查路由器 AP 隔离、本机防火墙和杀毒软件。")
      return result(
        level = "success",
        title = "局域网直连已打通",
        summary = "当前已选中 host↔host 路径，文件会在同 WiFi 设备间直传，不依赖服务端。",
        recommendations = recommendations,
      )
    }

    if (input.connectionDiagnostics.route == "public_p2p" && input.secureChannelReady) {
      pushRecommendation(recommendations, "现在可以开始传文件，服务端只负责握手，不转发文件内容。")
      pushRecommendation(recommendations, "如果后面再次失败，先保留这份诊断摘要，便于区分网络问题还是服务端问题。")
      return result(
        level = "success",
        title = "公网 P2P 已直连",
        summary = "当前已选中公网打洞后的候选对，文件会直接在两台设备之间传输。",
        recommendations = recommendations,
      )
    }

    if (input.secureChannelReady && (input.connectionType == "lan" || input.connectionType == "p2p")) {
      pushRecommendation(recommendations, "当前连接已经可以开始传文件，后续再刷新诊断可看到更明确的候选路径。")
      pushRecommendation(recommendations, "如果之后连接断开，再结合诊断摘要判断是局域网问题还是跨网打洞问题。")
      return result(
        level = "success",
        title = if (input.connectionType == "lan") "局域网会话已连通" else "公网会话已连通",
        summary = "数据通道和端到端加密都已经就绪，只是本次诊断还没拿到最终的已选候选路径。",
        recommendations = recommendations,
      )
    }

    if (input.channelReady && !input.secureChannelReady) {
      pushRecommendation(recommendations, "先等待端到端加密握手完成，再开始发送文件。")
      pushRecommendation(recommendations, "如果长时间停在这里，检查对端是否卡在连接中或已离开当前会话。")
      return result(
        level = "info",
        title = "通道已开，正在完成加密握手",
        summary = "WebRTC DataChannel 已打开，但应用层端到端加密还没有进入就绪态。",
        recommendations = recommendations,
      )
    }

    if (input.activeRoomExpired) {
      pushRecommendation(recommendations, "重新创建房间，或让对端重新发一个新的邀请串/房间号。")
      pushRecommendation(recommendations, "避免长时间停留在等待页，超过有效期后旧房间不能继续加入。")
      return result(
        level = "error",
        title = "房间已过期",
        summary = "当前房间的有效期已经结束，后续信令和打洞都不会再继续。",
        recommendations = recommendations,
      )
    }

    if (signalFailed) {
      pushRecommendation(recommendations, "先检查信令地址、端口、反向代理和防火墙，再重新执行“检查信令服务”。")
      pushRecommendation(recommendations, "如果两台设备此刻在同一 WiFi，可直接改走附近设备配对，不经过云端信令。")
      return result(
        level = "error",
        title = "信令服务当前不可达",
        summary = "客户端对 `/health`、`/version` 或 `/ice-config` 的检查没有通过，跨网 P2P 连接前置条件不足。",
        recommendations = recommendations,
      )
    }

    if (signalChecked && signalReachable && !signalIceConfigOk) {
      pushRecommendation(recommendations, "优先补齐 `/ice-config`，确保客户端能拿到当前 STUN 配置。")
      pushRecommendation(recommendations, "即使 WebSocket 能连上，没有稳定的 ICE 配置也会显著降低跨网直连成功率。")
      return result(
        level = "warning",
        title = "信令可达，但 ICE 配置异常",
        summary = "服务健康检查和版本接口可访问，但客户端没有拿到可用的 ICE 配置。",
        recommendations = recommendations,
      )
    }

    if (failed && input.connectionType == "lan") {
      pushRecommendation(recommendations, "确认两台设备在同一 WiFi，且接收端保持“局域网接收器已开启”。")
      pushRecommendation(recommendations, "如果列表里设备存在但点连失败，先刷新附近设备，获取最新的 4 位配对码和短时 token。")
      pushRecommendation(recommendations, "若仍失败，检查本机防火墙、杀毒软件或路由器是否开启了 AP 隔离。")
      return result(
        level = "warning",
        title = "局域网直连没有成功",
        summary = "本次同 WiFi 握手已经失败，通常是局域网配对信息过期、端口被拦截，或路由器隔离了设备互访。",
        recommendations = recommendations,
      )
    }

    if (failed && input.activeRoomCode.isNotBlank() && !input.signalingConnected && !input.channelReady) {
      pushRecommendation(recommendations, "让两端都重新连上信令，再重新创建或加入房间。")
      pushRecommendation(recommendations, "如果房间已经长时间空置，也要注意它可能已经过期。")
      return result(
        level = "error",
        title = "房间还在，但信令已经断开",
        summary = "当前房间存在过，但客户端与信令服务不再保持连接，所以后续 SDP/ICE 协商无法继续。",
        recommendations = recommendations,
      )
    }

    if (failed && input.connectionType != "lan" && !hasStunConfig) {
      pushRecommendation(recommendations, "先补齐 STUN 地址，再重新创建房间。")
      pushRecommendation(recommendations, "没有 STUN 时，跨网场景通常只能看到 host 候选，无法完成公网打洞。")
      return result(
        level = "error",
        title = "当前没有可用的 STUN 配置",
        summary = "跨网直连依赖 STUN 获取公网映射地址，但当前客户端没有拿到任何可用的 STUN 服务。",
        recommendations = recommendations,
      )
    }

    if (failed && input.connectionType != "lan" && observedOnlyHost) {
      pushRecommendation(recommendations, "当前更适合同 WiFi 直接互传；如果不在同一 WiFi，尝试更换支持 UDP 打洞的网络。")
      pushRecommendation(recommendations, "只观察到 host 候选，说明本次没有稳定拿到公网映射地址，跨网直连前提不足。")
      pushRecommendation(recommendations, "MVP 现在不带 TURN，中继兜底缺失时，这类网络会直接失败。")
      return result(
        level = "warning",
        title = "只观察到 host 候选",
        summary = "当前只看到了 ${describeCandidateTypes(observedCandidateTypes)} 候选，没有明显的公网映射候选，跨网打洞成功率会很低。",
        recommendations = recommendations,
      )
    }

    if (failed && input.connectionType != "lan" && observedSrflx) {
      pushRecommendation(recommendations, "已经拿到公网候选但仍未打通时，优先怀疑对称 NAT、校园网限制或运营商蜂窝内网。")
      pushRecommendation(recommendations, "如果两台设备能切到同一 WiFi，直接改走局域网模式通常更稳。")
      pushRecommendation(recommendations, "当前 MVP 不带 TURN，所以这类网络下跨网直连会失败是预期边界。")
      return result(
        level = "warning",
        title = "已拿到公网候选，但仍未直连成功",
        summary = "当前已经观察到 ${describeCandidateTypes(observedCandidateTypes)} 候选，说明 STUN 基本工作过，但最终候选对没有建立成功。",
        recommendations = recommendations,
      )
    }

    if (failed && input.connectionType != "lan") {
      pushRecommendation(recommendations, "先复制诊断摘要，确认是否拿到了可用候选和 STUN 配置。")
      pushRecommendation(recommendations, "如果两台设备在同一 WiFi，优先切到局域网直连；如果跨网，尝试更换一个更开放的网络环境。")
      pushRecommendation(recommendations, "MVP 当前没有 TURN，中继兜底缺失时，复杂 NAT 会直接导致失败。")
      return result(
        level = "warning",
        title = "公网直连未成功建立",
        summary = "本次房间和打洞流程没有走通，但当前诊断还不足以唯一定位是服务配置问题还是网络边界问题。",
        recommendations = recommendations,
      )
    }

    if (input.connectionState == "connecting" || input.iceState == "checking") {
      pushRecommendation(recommendations, "先等待 ICE 候选协商结束，再判断是否真的失败。")
      pushRecommendation(recommendations, "如果长时间不进入已连接态，再刷新一次连接诊断与信令自检。")
      return result(
        level = "info",
        title = "正在协商直连路径",
        summary = "客户端正在交换 SDP/ICE 并尝试选择可用的候选对，这一阶段还不能判定最终是否成功。",
        recommendations = recommendations,
      )
    }

    if (input.activeRoomCode.isNotBlank() && input.signalingConnected && !input.channelReady) {
      pushRecommendation(recommendations, "等待对端加入房间，或确认对端是否仍停留在当前房间页。")
      pushRecommendation(recommendations, "如果你已经检查过信令服务，可继续观察是否会进入连接中状态。")
      return result(
        level = "info",
        title = "房间已就绪，等待进入直连阶段",
        summary = "当前房间和信令连接都正常，但数据通道还没有开始建立，通常说明还在等对端动作。",
        recommendations = recommendations,
      )
    }

    if (signalChecked && signalReachable && hasStunConfig) {
      pushRecommendation(recommendations, "可以直接创建房间做一次公网 P2P 直连测试。")
      pushRecommendation(recommendations, "如果两台设备在同一 WiFi，也可以优先使用附近设备列表，完全不走服务端。")
      return result(
        level = "info",
        title = "跨网前置条件基本就绪",
        summary = "当前信令服务和 STUN 配置看起来可用，已经具备发起公网 P2P 直连的基本条件。",
        recommendations = recommendations,
      )
    }

    pushRecommendation(recommendations, "同 WiFi 场景优先使用附近设备直连；跨网再使用房间号或邀请串。")
    pushRecommendation(recommendations, "如果准备做跨网测试，建议先执行一次信令服务检查。")
    return result(
      level = "neutral",
      title = "等待发起连接",
      summary = "当前还没有进入有效的直连协商阶段，可以先选择局域网设备，或创建一个公网房间。",
      recommendations = recommendations,
    )
  }

  private fun flattenIceServerUrls(iceServers: List<IceServer>): List<String> {
    return iceServers
      .flatMap { it.urls }
      .map { it.trim() }
      .filter { it.isNotEmpty() }
      .distinct()
  }

  private fun normalizeCandidateTypes(candidateTypes: List<String>): List<String> {
    return candidateTypes
      .map { it.trim().lowercase() }
      .filter { it.isNotEmpty() }
      .distinct()
  }

  private fun hasCandidateType(candidateTypes: List<String>, expectedTypes: List<String>): Boolean {
    val normalizedCandidates = normalizeCandidateTypes(candidateTypes)
    return expectedTypes.any { normalizedCandidates.contains(it) }
  }

  private fun describeCandidateTypes(candidateTypes: List<String>): String {
    val normalized = normalizeCandidateTypes(candidateTypes)
    return if (normalized.isNotEmpty()) normalized.joinToString(" / ") else "未观察到"
  }

  private fun pushRecommendation(recommendations: MutableList<String>, message: String) {
    if (message.isBlank() || recommendations.contains(message)) {
      return
    }

    recommendations += message
  }

  private fun result(
    level: String,
    title: String,
    summary: String,
    recommendations: List<String>,
  ): ConnectionAdvisorResult {
    return ConnectionAdvisorResult(
      level = level,
      title = title,
      summary = summary,
      recommendations = recommendations.take(4),
    )
  }
}
