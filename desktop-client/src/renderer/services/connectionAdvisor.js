function flattenIceServerUrls(iceServers = []) {
  const urls = [];

  for (const server of iceServers) {
    const serverUrls = Array.isArray(server?.urls) ? server.urls : [server?.urls];
    for (const url of serverUrls) {
      if (typeof url === "string" && url.trim()) {
        urls.push(url.trim());
      }
    }
  }

  return [...new Set(urls)];
}

function normalizeCandidateTypes(candidateTypes = []) {
  const normalized = [];

  for (const candidateType of candidateTypes) {
    const nextType = String(candidateType || "").trim().toLowerCase();
    if (!nextType || normalized.includes(nextType)) {
      continue;
    }

    normalized.push(nextType);
  }

  return normalized;
}

function hasCandidateType(candidateTypes, expectedTypes) {
  const normalizedCandidates = normalizeCandidateTypes(candidateTypes);
  return expectedTypes.some((expectedType) => normalizedCandidates.includes(expectedType));
}

function describeCandidateTypes(candidateTypes = []) {
  const normalized = normalizeCandidateTypes(candidateTypes);
  return normalized.length ? normalized.join(" / ") : "未观察到";
}

function pushRecommendation(recommendations, message) {
  if (!message || recommendations.includes(message)) {
    return;
  }

  recommendations.push(message);
}

function createAdvisorResult(payload = {}) {
  return {
    level: payload.level || "neutral",
    title: payload.title || "准备就绪",
    summary: payload.summary || "选择附近设备，或创建、加入房间。",
    recommendations: Array.isArray(payload.recommendations) ? payload.recommendations.slice(0, 4) : []
  };
}

export function analyzeConnectionAdvisor(input = {}) {
  const connectionType = input.connectionType || "idle";
  const connectionState = input.connectionState || "idle";
  const iceState = input.iceState || "new";
  const channelReady = Boolean(input.channelReady);
  const secureChannelReady = Boolean(input.secureChannelReady);
  const signalingConnected = Boolean(input.signalingConnected);
  const activeRoomCode = input.activeRoomCode || "";
  const activeRoomExpired = Boolean(input.activeRoomExpired);
  const currentIceServers = Array.isArray(input.currentIceServers) ? input.currentIceServers : [];
  const connectionDiagnostics = input.connectionDiagnostics ?? {};
  const signalProbe = input.signalProbe ?? {};
  const recommendations = [];

  const observedLocalCandidateTypes = normalizeCandidateTypes([
    ...(connectionDiagnostics.observedLocalCandidateTypes ?? []),
    connectionDiagnostics.localCandidateType || ""
  ]);
  const observedRemoteCandidateTypes = normalizeCandidateTypes([
    ...(connectionDiagnostics.observedRemoteCandidateTypes ?? []),
    connectionDiagnostics.remoteCandidateType || ""
  ]);
  const observedCandidateTypes = normalizeCandidateTypes([
    ...observedLocalCandidateTypes,
    ...observedRemoteCandidateTypes
  ]);
  const signalReachable = Boolean(signalProbe.checkedAt && signalProbe.reachable);
  const signalChecked = Boolean(signalProbe.checkedAt);
  const signalFailed = Boolean(signalChecked && !signalProbe.reachable);
  const signalIceConfigOk = Boolean(signalProbe.iceConfig?.ok);
  const iceUrls = [
    ...flattenIceServerUrls(currentIceServers),
    ...(Array.isArray(signalProbe.iceConfig?.stunUrls) ? signalProbe.iceConfig.stunUrls : [])
  ];
  const hasIceConfig = iceUrls.length > 0;
  const observedSrflx = hasCandidateType(observedCandidateTypes, ["srflx", "prflx"]);
  const observedRelay = hasCandidateType(observedCandidateTypes, ["relay"]);
  const turnAdvice = observedRelay || iceUrls.some((url) => /^turns?:/i.test(url))
    ? "检查 TURN 中继的连通性。"
    : "直连受限时，可配置 TURN 中继。";
  const observedOnlyHost = observedCandidateTypes.length > 0 && !observedSrflx && !observedRelay;
  const failed = connectionType === "failed" || connectionState === "failed" || iceState === "failed";

  if (connectionDiagnostics.route === "lan_host" && secureChannelReady) {
    pushRecommendation(recommendations, "现在可以直接发送单文件、多文件或整个文件夹。");
    pushRecommendation(recommendations, "如果速度异常，优先排查路由器 AP 隔离、本机防火墙和杀毒软件。");
    return createAdvisorResult({
      level: "success",
      title: "局域网直连已打通",
      summary: "已选中 host↔host 路径，文件在两台设备间直传。",
      recommendations
    });
  }

  if (connectionDiagnostics.route === "public_p2p" && secureChannelReady) {
    return createAdvisorResult({
      level: "success",
      title: "公网 P2P 已直连",
      summary: "文件在两台设备间直传，信令服务器只协助建立连接。"
    });
  }

  if (connectionDiagnostics.route === "turn_relay" && secureChannelReady) {
    return createAdvisorResult({
      level: "success",
      title: "已通过 TURN 中继连接",
      summary: "TURN 中继转发加密数据，信令服务器只协助建立连接。"
    });
  }

  if (secureChannelReady && ["lan", "p2p"].includes(connectionType)) {
    return createAdvisorResult({
      level: "success",
      title: "设备已连接",
      summary: "文件加密已就绪，传输路径待确认。"
    });
  }

  if (channelReady && !secureChannelReady) {
    pushRecommendation(recommendations, "先等待端到端加密握手完成，再开始发送文件。");
    pushRecommendation(recommendations, "如果长时间停在这里，检查对端是否卡在连接中或已离开当前会话。");
    return createAdvisorResult({
      level: "info",
      title: "通道已开，正在完成加密握手",
      summary: "WebRTC DataChannel 已打开，但应用层端到端加密还没有进入就绪态。",
      recommendations
    });
  }

  if (activeRoomExpired) {
    pushRecommendation(recommendations, "重新创建房间，或让对端重新发一个新的邀请串/房间号。");
    pushRecommendation(recommendations, "避免长时间停留在等待页，超过有效期后旧房间不能继续加入。");
    return createAdvisorResult({
      level: "error",
      title: "房间已过期",
      summary: "当前房间的有效期已经结束，后续信令和打洞都不会再继续。",
      recommendations
    });
  }

  if (signalFailed) {
    pushRecommendation(recommendations, "先检查信令地址、端口、反向代理和防火墙，再重新执行“检查信令服务”。");
    pushRecommendation(recommendations, "如果两台设备此刻在同一 WiFi，可直接改走附近设备配对，不经过云端信令。");
    return createAdvisorResult({
      level: "error",
      title: "信令服务当前不可达",
      summary: "客户端对 `/health`、`/version` 或 `/ice-config` 的检查没有通过，跨网 P2P 连接前置条件不足。",
      recommendations
    });
  }

  if (signalChecked && signalReachable && !signalIceConfigOk) {
    pushRecommendation(recommendations, "检查 `/ice-config` 返回的 STUN 和 TURN 配置。");
    return createAdvisorResult({
      level: "warning",
      title: "信令可达，但 ICE 配置异常",
      summary: "服务健康检查和版本接口可访问，但客户端没有拿到可用的 ICE 配置。",
      recommendations
    });
  }

  if (failed && connectionType === "lan") {
    pushRecommendation(recommendations, "确认两台设备在同一 WiFi，且接收端保持“局域网接收器已开启”。");
    pushRecommendation(recommendations, "如果列表里设备存在但点连失败，先刷新附近设备，获取最新的 4 位配对码和短时 token。");
    pushRecommendation(recommendations, "若仍失败，检查本机防火墙、杀毒软件或路由器是否开启了 AP 隔离。");
    return createAdvisorResult({
      level: "warning",
      title: "局域网直连没有成功",
      summary: "本次同 WiFi 握手已经失败，通常是局域网配对信息过期、端口被拦截，或路由器隔离了设备互访。",
      recommendations
    });
  }

  if (failed && activeRoomCode && !signalingConnected && !channelReady) {
    pushRecommendation(recommendations, "让两端都重新连上信令，再重新创建或加入房间。");
    pushRecommendation(recommendations, "如果房间已经长时间空置，也要注意它可能已经过期。");
    return createAdvisorResult({
      level: "error",
      title: "房间还在，但信令已经断开",
      summary: "当前房间存在过，但客户端与信令服务不再保持连接，所以后续 SDP/ICE 协商无法继续。",
      recommendations
    });
  }

  if (failed && connectionType !== "lan" && !hasIceConfig && !observedRelay && !observedSrflx) {
    pushRecommendation(recommendations, "检查信令服务的 ICE 配置后重试。");
    return createAdvisorResult({
      level: "error",
      title: "未获取到 STUN 或 TURN 配置",
      summary: "STUN 可协助跨网直连，TURN 可提供中继。",
      recommendations
    });
  }

  if (failed && connectionType !== "lan" && observedOnlyHost) {
    pushRecommendation(recommendations, turnAdvice);
    return createAdvisorResult({
      level: "warning",
      title: "只观察到 host 候选",
      summary: "只有 host 候选，未发现公网映射或中继候选。",
      recommendations
    });
  }

  if (failed && connectionType !== "lan" && observedSrflx) {
    pushRecommendation(recommendations, turnAdvice);
    return createAdvisorResult({
      level: "warning",
      title: "已获取公网候选，连接仍失败",
      summary: `已观察到 ${describeCandidateTypes(observedCandidateTypes)} 候选，请检查网络限制。`,
      recommendations
    });
  }

  if (failed && connectionType !== "lan") {
    pushRecommendation(recommendations, turnAdvice);
    return createAdvisorResult({
      level: "warning",
      title: "设备连接失败",
      summary: "请检查网络和 ICE 配置。",
      recommendations
    });
  }

  if (connectionState === "connecting" || iceState === "checking") {
    pushRecommendation(recommendations, "先等待 ICE 候选协商结束，再判断是否真的失败。");
    pushRecommendation(recommendations, "如果长时间不进入已连接态，再刷新一次连接诊断与信令自检。");
    return createAdvisorResult({
      level: "info",
      title: "正在协商传输路径",
      summary: "正在尝试可用的 ICE 候选对。",
      recommendations
    });
  }

  if (activeRoomCode && signalingConnected && !channelReady) {
    pushRecommendation(recommendations, "等待对端加入房间，或确认对端是否仍停留在当前房间页。");
    pushRecommendation(recommendations, "如果你已经检查过信令服务，可继续观察是否会进入连接中状态。");
    return createAdvisorResult({
      level: "info",
      title: "房间已就绪",
      summary: "信令已连接，等待建立数据通道。",
      recommendations
    });
  }

  if (signalChecked && signalReachable && hasIceConfig) {
    return createAdvisorResult({
      level: "info",
      title: "信令可达，已获取 ICE 配置",
      summary: "可创建或加入房间。"
    });
  }

  pushRecommendation(recommendations, "同 WiFi 场景优先使用附近设备直连；跨网再使用房间号或邀请串。");
  pushRecommendation(recommendations, "如果准备做跨网测试，建议先执行一次信令服务检查。");
  return createAdvisorResult({
    level: "neutral",
    title: "等待发起连接",
    recommendations
  });
}
