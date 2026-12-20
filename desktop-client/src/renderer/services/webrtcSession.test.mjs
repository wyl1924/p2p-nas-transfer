import assert from "node:assert/strict";
import test from "node:test";

import { WebRTCSession, summarizeCandidateTypesFromSdp, summarizeConnectionDiagnostics } from "./webrtcSession.js";

test("summarizeConnectionDiagnostics identifies a LAN host-to-host candidate pair", () => {
  const diagnostics = summarizeConnectionDiagnostics([
    {
      id: "transport-1",
      type: "transport",
      selectedCandidatePairId: "pair-1"
    },
    {
      id: "pair-1",
      type: "candidate-pair",
      state: "succeeded",
      localCandidateId: "local-1",
      remoteCandidateId: "remote-1",
      currentRoundTripTime: 0.012,
      bytesSent: 4096,
      bytesReceived: 8192
    },
    {
      id: "local-1",
      type: "local-candidate",
      candidateType: "host",
      address: "192.168.1.11",
      port: 53124,
      protocol: "udp",
      networkType: "wifi"
    },
    {
      id: "remote-1",
      type: "remote-candidate",
      candidateType: "host",
      address: "192.168.1.25",
      port: 60888,
      protocol: "udp"
    }
  ]);

  assert.equal(diagnostics.available, true);
  assert.equal(diagnostics.route, "lan_host");
  assert.equal(diagnostics.localCandidateType, "host");
  assert.equal(diagnostics.remoteCandidateType, "host");
  assert.equal(diagnostics.localCandidateAddress, "192.168.1.11:53124");
  assert.equal(diagnostics.remoteCandidateAddress, "192.168.1.25:60888");
  assert.equal(diagnostics.transportProtocol, "udp");
  assert.equal(diagnostics.currentRoundTripTimeMs, 12);
  assert.equal(diagnostics.bytesSent, 4096);
  assert.equal(diagnostics.bytesReceived, 8192);
});

test("summarizeConnectionDiagnostics falls back to nominated candidate pairs and detects public P2P", () => {
  const diagnostics = summarizeConnectionDiagnostics(
    [
      {
        id: "pair-2",
        type: "candidate-pair",
        nominated: true,
        state: "succeeded",
        localCandidateId: "local-2",
        remoteCandidateId: "remote-2"
      },
      {
        id: "local-2",
        type: "local-candidate",
        candidateType: "srflx",
        ip: "203.0.113.10",
        port: 50000,
        protocol: "udp"
      },
      {
        id: "remote-2",
        type: "remote-candidate",
        candidateType: "prflx",
        ip: "198.51.100.20",
        port: 43000,
        protocol: "udp"
      }
    ],
    {
      channelBufferedAmount: 2048,
      channelOpen: true
    }
  );

  assert.equal(diagnostics.available, true);
  assert.equal(diagnostics.route, "public_p2p");
  assert.equal(diagnostics.channelBufferedAmount, 2048);
  assert.equal(diagnostics.channelOpen, true);
  assert.equal(diagnostics.localCandidateAddress, "203.0.113.10:50000");
  assert.equal(diagnostics.remoteCandidateAddress, "198.51.100.20:43000");
});

test("summarizeConnectionDiagnostics returns an empty diagnostic snapshot when no selected pair exists", () => {
  const diagnostics = summarizeConnectionDiagnostics(null, {
    observedLocalCandidateTypes: ["host", "srflx"]
  });

  assert.equal(diagnostics.available, false);
  assert.equal(diagnostics.route, "unknown");
  assert.equal(diagnostics.localCandidateType, "");
  assert.equal(diagnostics.remoteCandidateType, "");
  assert.equal(diagnostics.currentRoundTripTimeMs, null);
  assert.deepEqual(diagnostics.observedLocalCandidateTypes, ["host", "srflx"]);
  assert.deepEqual(diagnostics.observedRemoteCandidateTypes, []);
});

test("summarizeCandidateTypesFromSdp extracts unique candidate types from SDP", () => {
  const candidateTypes = summarizeCandidateTypesFromSdp(`
v=0
o=- 46117317 2 IN IP4 127.0.0.1
s=-
t=0 0
a=candidate:1 1 udp 2122260223 192.168.1.10 54000 typ host
a=candidate:2 1 udp 1686052607 203.0.113.10 55000 typ srflx raddr 192.168.1.10 rport 54000
a=candidate:3 1 udp 1518280447 198.51.100.20 56000 typ srflx raddr 10.0.0.2 rport 56000
`);

  assert.deepEqual(candidateTypes, ["host", "srflx"]);
});

test("waitForIceGatheringComplete stops waiting when gathering timeout elapses", async () => {
  const session = new WebRTCSession({ iceGatheringTimeoutMs: 25 });
  const fakePeerConnection = new EventTarget();
  fakePeerConnection.iceGatheringState = "gathering";
  session.peerConnection = fakePeerConnection;

  const startedAt = Date.now();
  await session.waitForIceGatheringComplete();
  const elapsedMs = Date.now() - startedAt;

  assert.ok(elapsedMs >= 15);
  assert.ok(elapsedMs < 500);
});
