import test from "node:test";
import assert from "node:assert/strict";

import {
  MESSAGE_TYPES,
  assertEnvelope,
  createLanPairingSession,
  createRoomInvitePayload,
  createDiscoveryAnnouncement,
  createEnvelope,
  generatePairingCode,
  generatePairingToken,
  isLanPairingSessionExpired,
  isValidRoomCode,
  normalizeSignalUrl,
  normalizeTransferRelativePath,
  parseRoomInvitePayload,
  parseDiscoveryAnnouncement
} from "../src/index.js";

test("createEnvelope builds a valid protocol message", () => {
  const message = createEnvelope(MESSAGE_TYPES.CREATE_ROOM, { deviceName: "MacBook Pro" });

  assert.equal(message.type, MESSAGE_TYPES.CREATE_ROOM);
  assert.deepEqual(message.payload, { deviceName: "MacBook Pro" });
  assert.deepEqual(assertEnvelope(message), message);
});

test("assertEnvelope rejects invalid messages", () => {
  assert.throws(() => assertEnvelope(null), /must be an object/);
  assert.throws(() => assertEnvelope({ type: "unknown", payload: {} }), /invalid/);
  assert.throws(() => assertEnvelope({ type: MESSAGE_TYPES.PING }), /required/);
});

test("signal URLs normalize into websocket URLs", () => {
  assert.equal(normalizeSignalUrl("localhost:8080/ws"), "ws://localhost:8080/ws");
  assert.equal(normalizeSignalUrl("http://localhost:8080/ws"), "ws://localhost:8080/ws");
  assert.equal(normalizeSignalUrl("https://signal.example.com/ws"), "wss://signal.example.com/ws");
});

test("transfer relative paths normalize into safe portable paths", () => {
  assert.equal(normalizeTransferRelativePath("album\\2026\\cover.jpg", "cover.jpg"), "album/2026/cover.jpg");
  assert.equal(normalizeTransferRelativePath("./docs/../plans/spec.pdf", "spec.pdf"), "docs/plans/spec.pdf");
  assert.equal(normalizeTransferRelativePath("", "demo.txt"), "demo.txt");
});

test("room code validation keeps MVP pairing format strict", () => {
  assert.equal(isValidRoomCode("123456"), true);
  assert.equal(isValidRoomCode("12345"), false);
  assert.equal(isValidRoomCode("ABC123"), false);
});

test("room invite payloads round-trip between room creators and joiners", () => {
  const invitePayload = createRoomInvitePayload({
    roomId: "654321",
    signalUrl: "https://signal.example.com/ws"
  });

  assert.equal(
    invitePayload,
    "p2p://join?room=654321&signal=wss%3A%2F%2Fsignal.example.com%2Fws"
  );
  assert.deepEqual(parseRoomInvitePayload(invitePayload), {
    roomId: "654321",
    signalUrl: "wss://signal.example.com/ws"
  });
  assert.deepEqual(parseRoomInvitePayload("654321"), {
    roomId: "654321",
    signalUrl: ""
  });
  assert.deepEqual(parseRoomInvitePayload("https://transfer.example.com/?room=654321"), {
    roomId: "654321",
    signalUrl: "wss://transfer.example.com/ws"
  });
  assert.deepEqual(
    parseRoomInvitePayload("http://192.168.1.20:8080/?room=654321&signal=wss%3A%2F%2Fcustom.example.com%2Fws"),
    {
      roomId: "654321",
      signalUrl: "wss://custom.example.com/ws"
    }
  );
});

test("discovery announcements round-trip through JSON", () => {
  const session = createLanPairingSession({
    pairingToken: generatePairingToken(),
    pairingCode: generatePairingCode(),
    now: 1_700_000_000_000
  });
  const announcement = createDiscoveryAnnouncement({
    peerId: "peer-1",
    deviceName: "Mac mini",
    signalPort: 4444,
    pairingToken: session.pairingToken,
    pairingCode: session.pairingCode,
    expiresAt: session.expiresAt
  });

  const parsed = parseDiscoveryAnnouncement(JSON.stringify(announcement));

  assert.equal(parsed.peerId, "peer-1");
  assert.equal(parsed.deviceName, "Mac mini");
  assert.equal(parsed.signalPort, 4444);
  assert.equal(parsed.pairingToken, session.pairingToken);
  assert.equal(parsed.pairingCode, session.pairingCode);
  assert.equal(parsed.expiresAt, session.expiresAt);
});

test("LAN pairing sessions expire strictly by expiresAt", () => {
  const session = createLanPairingSession({
    pairingToken: "abc123",
    pairingCode: "2048",
    ttlMs: 5000,
    now: 10_000
  });

  assert.equal(session.expiresAt, 15_000);
  assert.equal(isLanPairingSessionExpired(session.expiresAt, 14_999), false);
  assert.equal(isLanPairingSessionExpired(session.expiresAt, 15_000), true);
});
