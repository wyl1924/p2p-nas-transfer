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
    summary: payload.summary || "先选择局域网设备，或创建一个公网房间开始直连。",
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
  const stunUrls = [
    ...flattenIceServerUrls(currentIceServers),
    ...(Array.isArray(signalProbe.iceConfig?.stunUrls) ? signalProbe.iceConfig.stunUrls : [])
  ];
  const uniqueStunUrls = [...new Set(stunUrls)];
  const hasStunConfig = uniqueStunUrls.length > 0;
  const observedSrflx = hasCandidateType(observedCandidateTypes, ["srflx", "prflx"]);
  const observedRelay = hasCandidateType(observedCandidateTypes, ["relay"]);
  const observedOnlyHost = observedCandidateTypes.length > 0 && !observedSrflx && !observedRelay;
  const failed = connectionType === "failed" || connectionState === "failed" || iceState === "failed";

  if (connectionDiagnostics.route === "lan_host" && secureChannelReady) {
    pushRecommendation(recommendations, "现在可以直接发送单文件、多文件或整个文件夹。");
    pushRecommendation(recommendations, "如果速度异常，优先排查路由器 AP 隔离、本机防火墙和杀毒软件。");
    return createAdvisorResult({
      level: "success",
      title: "局域网直连已打通",
      summary: "当前已选中 host↔host 路径，文件会在同 WiFi 设备间直传，不依赖服务端。",
      recommendations
    });
  }

  if (connectionDiagnostics.route === "public_p2p" && secureChannelReady) {
    pushRecommendation(recommendations, "现在可以开始传文件，服务端只负责握手，不转发文件内容。");
    pushRecommendation(recommendations, "如果后面再次失败，先保留这份诊断摘要，便于区分网络问题还是服务端问题。");
    return createAdvisorResult({
      level: "success",
      title: "公网 P2P 已直连",
      summary: "当前已选中公网打洞后的候选对，文件会直接在两台设备之间传输。",
      recommendations
    });
  }

  if (secureChannelReady && ["lan", "p2p"].includes(connectionType)) {
    pushRecommendation(recommendations, "当前连接已经可以开始传文件，后续再刷新诊断可看到更明确的候选路径。");
    pushRecommendation(recommendations, "如果之后连接断开，再结合诊断摘要判断是局域网问题还是跨网打洞问题。");
    return createAdvisorResult({
      level: "success",
      title: connectionType === "lan" ? "局域网会话已连通" : "公网会话已连通",
      summary: "数据通道和端到端加密都已经就绪，只是本次诊断还没拿到最终的已选候选路径。",
      recommendations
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
    pushRecommendation(recommendations, "优先补齐 `/ice-config`，确保客户端能拿到当前 STUN 配置。");
    pushRecommendation(recommendations, "即使 WebSocket 能连上，没有稳定的 ICE 配置也会显著降低跨网直连成功率。");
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

  if (failed && connectionType !== "lan" && !hasStunConfig) {
    pushRecommendation(recommendations, "先补齐 STUN 地址，再重新创建房间。");
    pushRecommendation(recommendations, "没有 STUN 时，跨网场景通常只能看到 host 候选，无法完成公网打洞。");
    return createAdvisorResult({
      level: "error",
      title: "当前没有可用的 STUN 配置",
      summary: "跨网直连依赖 STUN 获取公网映射地址，但当前客户端没有拿到任何可用的 STUN 服务。",
      recommendations
    });
  }

  if (failed && connectionType !== "lan" && observedOnlyHost) {
    pushRecommendation(recommendations, "当前更适合同 WiFi 直接互传；如果不在同一 WiFi，尝试更换支持 UDP 打洞的网络。");
    pushRecommendation(recommendations, "只观察到 host 候选，说明本次没有稳定拿到公网映射地址，跨网直连前提不足。");
    pushRecommendation(recommendations, "MVP 现在不带 TURN，中继兜底缺失时，这类网络会直接失败。");
    return createAdvisorResult({
      level: "warning",
      title: "只观察到 host 候选",
      summary: `当前只看到了 ${describeCandidateTypes(observedCandidateTypes)} 候选，没有明显的公网映射候选，跨网打洞成功率会很低。`,
      recommendations
    });
  }

  if (failed && connectionType !== "lan" && observedSrflx) {
    pushRecommendation(recommendations, "已经拿到公网候选但仍未打通时，优先怀疑对称 NAT、校园网限制或运营商蜂窝内网。");
    pushRecommendation(recommendations, "如果两台设备能切到同一 WiFi，直接改走局域网模式通常更稳。");
    pushRecommendation(recommendations, "当前 MVP 不带 TURN，所以这类网络下跨网直连会失败是预期边界。");
    return createAdvisorResult({
      level: "warning",
      title: "已拿到公网候选，但仍未直连成功",
      summary: `当前已经观察到 ${describeCandidateTypes(observedCandidateTypes)} 候选，说明 STUN 基本工作过，但最终候选对没有建立成功。`,
      recommendations
    });
  }

  if (failed && connectionType !== "lan") {
    pushRecommendation(recommendations, "先复制诊断摘要，确认是否拿到了可用候选和 STUN 配置。");
    pushRecommendation(recommendations, "如果两台设备在同一 WiFi，优先切到局域网直连；如果跨网，尝试更换一个更开放的网络环境。");
    pushRecommendation(recommendations, "MVP 当前没有 TURN，中继兜底缺失时，复杂 NAT 会直接导致失败。");
    return createAdvisorResult({
      level: "warning",
      title: "公网直连未成功建立",
      summary: "本次房间和打洞流程没有走通，但当前诊断还不足以唯一定位是服务配置问题还是网络边界问题。",
      recommendations
    });
  }

  if (connectionState === "connecting" || iceState === "checking") {
    pushRecommendation(recommendations, "先等待 ICE 候选协商结束，再判断是否真的失败。");
    pushRecommendation(recommendations, "如果长时间不进入已连接态，再刷新一次连接诊断与信令自检。");
    return createAdvisorResult({
      level: "info",
      title: "正在协商直连路径",
      summary: "客户端正在交换 SDP/ICE 并尝试选择可用的候选对，这一阶段还不能判定最终是否成功。",
      recommendations
    });
  }

  if (activeRoomCode && signalingConnected && !channelReady) {
    pushRecommendation(recommendations, "等待对端加入房间，或确认对端是否仍停留在当前房间页。");
    pushRecommendation(recommendations, "如果你已经检查过信令服务，可继续观察是否会进入连接中状态。");
    return createAdvisorResult({
      level: "info",
      title: "房间已就绪，等待进入直连阶段",
      summary: "当前房间和信令连接都正常，但数据通道还没有开始建立，通常说明还在等对端动作。",
      recommendations
    });
  }

  if (signalChecked && signalReachable && hasStunConfig) {
    pushRecommendation(recommendations, "可以直接创建房间做一次公网 P2P 直连测试。");
    pushRecommendation(recommendations, "如果两台设备在同一 WiFi，也可以优先使用附近设备列表，完全不走服务端。");
    return createAdvisorResult({
      level: "info",
      title: "跨网前置条件基本就绪",
      summary: "当前信令服务和 STUN 配置看起来可用，已经具备发起公网 P2P 直连的基本条件。",
      recommendations
    });
  }

  pushRecommendation(recommendations, "同 WiFi 场景优先使用附近设备直连；跨网再使用房间号或邀请串。");
  pushRecommendation(recommendations, "如果准备做跨网测试，建议先执行一次信令服务检查。");
  return createAdvisorResult({
    level: "neutral",
    title: "等待发起连接",
    summary: "当前还没有进入有效的直连协商阶段，可以先选择局域网设备，或创建一个公网房间。",
    recommendations
  });
}
