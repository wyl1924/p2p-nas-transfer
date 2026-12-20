import assert from "node:assert/strict";
import test from "node:test";

import { analyzeConnectionAdvisor } from "./connectionAdvisor.js";

test("analyzeConnectionAdvisor reports a successful LAN route", () => {
  const result = analyzeConnectionAdvisor({
    secureChannelReady: true,
    connectionDiagnostics: {
      route: "lan_host"
    }
  });

  assert.equal(result.level, "success");
  assert.equal(result.title, "局域网直连已打通");
  assert.match(result.summary, /host↔host/);
});

test("analyzeConnectionAdvisor flags unreachable signaling before public P2P", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "p2p",
    signalProbe: {
      checkedAt: Date.now(),
      reachable: false
    }
  });

  assert.equal(result.level, "error");
  assert.equal(result.title, "信令服务当前不可达");
  assert.equal(result.recommendations.length >= 1, true);
});

test("analyzeConnectionAdvisor explains host-only public candidates after failure", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "failed",
    connectionState: "failed",
    activeRoomCode: "123456",
    signalingConnected: true,
    currentIceServers: [
      {
        urls: ["stun:stun.l.google.com:19302"]
      }
    ],
    connectionDiagnostics: {
      observedLocalCandidateTypes: ["host"],
      observedRemoteCandidateTypes: ["host"]
    }
  });

  assert.equal(result.level, "warning");
  assert.equal(result.title, "只观察到 host 候选");
  assert.match(result.summary, /host/);
  assert.match(result.recommendations.join(""), /可配置 TURN 中继/);
});

test("analyzeConnectionAdvisor distinguishes TURN forwarding from signaling on a selected relay route", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "p2p",
    channelReady: true,
    secureChannelReady: true,
    connectionDiagnostics: { route: "turn_relay" }
  });

  assert.equal(result.level, "success");
  assert.match(result.title, /TURN 中继/);
  assert.match(result.summary, /转发加密数据.*信令服务器只协助建立连接/);
});

test("analyzeConnectionAdvisor does not infer a selected route from observed candidates", () => {
  for (const route of ["unknown", "direct_unknown"]) {
    const result = analyzeConnectionAdvisor({
      connectionType: "p2p",
      channelReady: true,
      secureChannelReady: true,
      connectionDiagnostics: { route, observedLocalCandidateTypes: ["host", "relay"] }
    });

    assert.equal(result.level, "success");
    assert.match(result.summary, /路径待确认/);
    assert.doesNotMatch(JSON.stringify(result), /直连|中继/);
  }
});

test("analyzeConnectionAdvisor suggests checking an existing TURN server after a failure", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "failed",
    currentIceServers: [{ urls: "turns:relay.example.org" }]
  });

  assert.equal(result.level, "warning");
  assert.match(result.recommendations.join(""), /检查 TURN 中继/);
});

test("analyzeConnectionAdvisor explains strict NAT style failures when srflx exists", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "failed",
    iceState: "failed",
    activeRoomCode: "654321",
    signalingConnected: true,
    currentIceServers: [
      {
        urls: ["stun:stun.l.google.com:19302"]
      }
    ],
    connectionDiagnostics: {
      observedLocalCandidateTypes: ["host", "srflx"],
      observedRemoteCandidateTypes: ["host", "srflx"]
    }
  });

  assert.equal(result.level, "warning");
  assert.equal(result.title, "已获取公网候选，连接仍失败");
  assert.match(result.summary, /srflx/);
});
