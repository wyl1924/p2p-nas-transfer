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
});

test("analyzeConnectionAdvisor still reports success when the session is ready before route stats arrive", () => {
  const result = analyzeConnectionAdvisor({
    connectionType: "p2p",
    channelReady: true,
    secureChannelReady: true,
    connectionDiagnostics: {
      route: "unknown"
    }
  });

  assert.equal(result.level, "success");
  assert.equal(result.title, "公网会话已连通");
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
  assert.equal(result.title, "已拿到公网候选，但仍未直连成功");
  assert.match(result.summary, /srflx/);
});
