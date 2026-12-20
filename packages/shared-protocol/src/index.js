export const MESSAGE_TYPES = Object.freeze({
  CREATE_ROOM: "create_room",
  ROOM_CREATED: "room_created",
  JOIN_ROOM: "join_room",
  ROOM_JOINED: "room_joined",
  PEER_JOINED: "peer_joined",
  OFFER: "offer",
  ANSWER: "answer",
  ICE_CANDIDATE: "ice_candidate",
  PEER_LEFT: "peer_left",
  ERROR: "error",
  PING: "ping",
  PONG: "pong"
});

export const REMOTE_CONNECTION_TYPES = Object.freeze({
  LAN: "lan",
  P2P: "p2p",
  FAILED: "failed"
});

export const DISCOVERY_MULTICAST_ADDRESS = "239.255.42.99";
export const DISCOVERY_PORT = 41235;
export const DISCOVERY_ANNOUNCE_INTERVAL_MS = 1500;
export const DISCOVERY_PEER_TTL_MS = 5000;
export const LAN_SIGNAL_TIMEOUT_MS = 30000;
export const LAN_PAIRING_SESSION_TTL_MS = 2 * 60 * 1000;
export const DEFAULT_STUN_URLS = ["stun:stun.l.google.com:19302"];
export const DEFAULT_TRANSFER_CHUNK_SIZE = 64 * 1024;
export const ROOM_INVITE_URI_PREFIX = "p2p://join";

export const TRANSFER_CONTROL_KINDS = Object.freeze({
  HELLO: "hello",
  FILE_MANIFEST: "file_manifest",
  FILE_RESUME_REQUEST: "file_resume_request",
  FILE_RESUME_ACK: "file_resume_ack",
  FILE_COMPLETE: "file_complete",
  FILE_ERROR: "file_error",
  FILE_LIST_REQUEST: "file_list_request",
  FILE_LIST_RESPONSE: "file_list_response",
  FILE_PULL_REQUEST: "file_pull_request",
  FILE_PULL_RESPONSE: "file_pull_response"
});

const ENVELOPE_TYPES = new Set(Object.values(MESSAGE_TYPES));

export function generateClientId() {
  if (typeof globalThis.crypto?.randomUUID === "function") {
    return globalThis.crypto.randomUUID();
  }

  const bytes = new Uint8Array(16);
  if (typeof globalThis.crypto?.getRandomValues === "function") {
    globalThis.crypto.getRandomValues(bytes);
  } else {
    for (let index = 0; index < bytes.length; index += 1) {
      bytes[index] = Math.floor(Math.random() * 256);
    }
  }

  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;

  const hex = Array.from(bytes, (value) => value.toString(16).padStart(2, "0")).join("");
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

export function generatePairingToken() {
  const bytes = new Uint8Array(16);
  globalThis.crypto.getRandomValues(bytes);
  return Array.from(bytes, (value) => value.toString(16).padStart(2, "0")).join("");
}

export function generatePairingCode() {
  const bytes = new Uint16Array(1);
  globalThis.crypto.getRandomValues(bytes);
  const value = bytes[0] % 10000;
  return String(value).padStart(4, "0");
}

export function createLanPairingSession({
  pairingToken = generatePairingToken(),
  pairingCode = generatePairingCode(),
  ttlMs = LAN_PAIRING_SESSION_TTL_MS,
  now = Date.now()
} = {}) {
  const normalizedToken = String(pairingToken ?? "").trim();
  const normalizedCode = String(pairingCode ?? "").trim();
  const normalizedTtlMs = Number(ttlMs);
  const normalizedNow = Number(now);

  if (!normalizedToken) {
    throw new Error("pairingToken is required");
  }

  if (!/^[0-9]{4}$/.test(normalizedCode)) {
    throw new Error("pairingCode must be a 4 digit code");
  }

  if (!Number.isFinite(normalizedTtlMs) || normalizedTtlMs <= 0) {
    throw new Error("ttlMs must be a positive number");
  }

  if (!Number.isFinite(normalizedNow) || normalizedNow <= 0) {
    throw new Error("now must be a positive timestamp");
  }

  return {
    pairingToken: normalizedToken,
    pairingCode: normalizedCode,
    expiresAt: Math.floor(normalizedNow + normalizedTtlMs)
  };
}

export function isLanPairingSessionExpired(expiresAt, now = Date.now()) {
  const normalizedExpiresAt = Number(expiresAt);
  return Number.isFinite(normalizedExpiresAt) && normalizedExpiresAt > 0 && normalizedExpiresAt <= now;
}

export function isValidRoomCode(value) {
  return /^[0-9]{6}$/.test(String(value ?? "").trim());
}

export function normalizeRoomCode(value) {
  return String(value ?? "").trim();
}

export function normalizeTransferRelativePath(value, fallbackName = "") {
  const normalized = String(value ?? "")
    .trim()
    .replace(/\\/g, "/")
    .replace(/^\.\/+/, "");

  const segments = normalized
    .split("/")
    .map((segment) => segment.trim())
    .filter((segment) => segment && segment !== "." && segment !== "..");

  if (segments.length > 0) {
    return segments.join("/");
  }

  return String(fallbackName ?? "")
    .trim()
    .replace(/\\/g, "/")
    .split("/")
    .map((segment) => segment.trim())
    .filter(Boolean)
    .join("/");
}

export function normalizeSignalUrl(value) {
  const raw = String(value ?? "").trim();
  if (!raw) {
    return "";
  }

  if (raw.startsWith("ws://") || raw.startsWith("wss://")) {
    return raw;
  }

  if (raw.startsWith("http://")) {
    return `ws://${raw.slice("http://".length)}`;
  }

  if (raw.startsWith("https://")) {
    return `wss://${raw.slice("https://".length)}`;
  }

  return `ws://${raw}`;
}

export function createRoomInvitePayload({ roomId, signalUrl } = {}) {
  const normalizedRoomCode = normalizeRoomCode(roomId);
  if (!isValidRoomCode(normalizedRoomCode)) {
    throw new Error("roomId must be a 6 digit code");
  }

  const normalizedSignalUrl = normalizeSignalUrl(signalUrl);
  if (!normalizedSignalUrl) {
    throw new Error("signalUrl is required");
  }

  const params = new URLSearchParams({
    room: normalizedRoomCode,
    signal: normalizedSignalUrl
  });

  return `${ROOM_INVITE_URI_PREFIX}?${params.toString()}`;
}

export function parseRoomInvitePayload(value) {
  const raw = String(value ?? "").trim();
  if (!raw) {
    throw new Error("invite payload is required");
  }

  if (isValidRoomCode(raw)) {
    return {
      roomId: normalizeRoomCode(raw),
      signalUrl: ""
    };
  }

  if (raw.startsWith("http://") || raw.startsWith("https://")) {
    const inviteUrl = new URL(raw);
    const roomId = normalizeRoomCode(inviteUrl.searchParams.get("room"));
    const explicitSignal = inviteUrl.searchParams.get("signal");
    const derivedSignal = `${inviteUrl.protocol === "https:" ? "wss:" : "ws:"}//${inviteUrl.host}/ws`;
    const signalUrl = normalizeSignalUrl(explicitSignal || derivedSignal);

    if (!isValidRoomCode(roomId)) {
      throw new Error("invite payload room code is invalid");
    }

    return {
      roomId,
      signalUrl
    };
  }

  if (!raw.startsWith(`${ROOM_INVITE_URI_PREFIX}?`)) {
    throw new Error("invite payload format is invalid");
  }

  const inviteUrl = new URL(raw);
  const roomId = normalizeRoomCode(inviteUrl.searchParams.get("room"));
  const signalUrl = normalizeSignalUrl(inviteUrl.searchParams.get("signal"));

  if (!isValidRoomCode(roomId)) {
    throw new Error("invite payload room code is invalid");
  }

  if (!signalUrl) {
    throw new Error("invite payload signal url is missing");
  }

  return {
    roomId,
    signalUrl
  };
}

export function createEnvelope(type, payload = {}) {
  if (!ENVELOPE_TYPES.has(type)) {
    throw new Error(`unsupported message type: ${type}`);
  }

  return {
    type,
    payload
  };
}

export function assertEnvelope(value) {
  if (!value || typeof value !== "object") {
    throw new Error("message envelope must be an object");
  }

  if (!ENVELOPE_TYPES.has(value.type)) {
    throw new Error(`message type is invalid: ${value.type}`);
  }

  if (!("payload" in value)) {
    throw new Error("message payload is required");
  }

  return value;
}

export function createDiscoveryAnnouncement({
  peerId,
  deviceName,
  signalPort,
  pairingToken,
  pairingCode,
  expiresAt,
  protocolVersion = 1
}) {
  if (!peerId) {
    throw new Error("peerId is required");
  }

  if (!deviceName) {
    throw new Error("deviceName is required");
  }

  if (!Number.isInteger(signalPort) || signalPort <= 0) {
    throw new Error("signalPort must be a positive integer");
  }

  if (!Number.isInteger(expiresAt) || expiresAt <= 0) {
    throw new Error("expiresAt must be a positive integer");
  }

  return {
    kind: "announce",
    protocolVersion,
    peerId,
    deviceName,
    signalPort,
    pairingToken,
    pairingCode,
    expiresAt,
    announcedAt: Date.now()
  };
}

export function parseDiscoveryAnnouncement(buffer) {
  const text = Buffer.isBuffer(buffer) ? buffer.toString("utf8") : String(buffer ?? "");
  const value = JSON.parse(text);

  if (!value || value.kind !== "announce") {
    throw new Error("unsupported discovery message");
  }

  if (!value.peerId || !value.deviceName) {
    throw new Error("discovery message is incomplete");
  }

  return {
    ...value,
    signalPort: Number(value.signalPort) || 0,
    pairingToken: String(value.pairingToken ?? ""),
    pairingCode: String(value.pairingCode ?? ""),
    expiresAt: Number(value.expiresAt) || 0
  };
}
