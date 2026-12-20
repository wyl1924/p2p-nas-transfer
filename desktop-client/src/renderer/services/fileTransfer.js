import { loadTransferCrypto } from "./transferCrypto.js";
import {
  DEFAULT_TRANSFER_CHUNK_SIZE,
  TRANSFER_CONTROL_KINDS,
  generateClientId,
  normalizeTransferRelativePath
} from "@p2p/shared-protocol";

export { TRANSFER_CONTROL_KINDS };

export function createPeerMessageHandler({ isActive, onMessage, onError }) {
  let pending = Promise.resolve();

  async function dispatch(payload) {
    if (!isActive()) return;
    try {
      await onMessage(payload, isActive);
    } catch (error) {
      if (isActive()) onError(error);
    }
  }

  return (payload) => {
    // A pull can start an outbound transfer that awaits the peer's resume request.
    // Neither side of that negotiation may block the inbound file stream.
    if (
      payload?.kind === TRANSFER_CONTROL_KINDS.FILE_PULL_REQUEST ||
      payload?.kind === TRANSFER_CONTROL_KINDS.FILE_RESUME_REQUEST
    ) {
      return dispatch(payload);
    }

    // RTCDataChannel orders events, but doesn't wait for async decryption or verification.
    pending = pending.then(() => dispatch(payload));
    return pending;
  };
}

export async function createOutgoingTransfer(file, options = {}) {
  const buffer =
    options.buffer instanceof ArrayBuffer
      ? options.buffer
      : ArrayBuffer.isView(options.buffer)
        ? options.buffer.buffer.slice(options.buffer.byteOffset, options.buffer.byteOffset + options.buffer.byteLength)
        : await file.arrayBuffer();
  const fileName = options.name ?? file?.name;
  const sha256 = await digestArrayBuffer(buffer);
  const relativePath = normalizeTransferRelativePath(
    options.relativePath ?? file?.webkitRelativePath,
    fileName
  );
  const fileSize = Number.isFinite(options.size) ? options.size : (file?.size ?? buffer.byteLength);
  const mimeType = options.mimeType || file?.type || file?.mimeType || "application/octet-stream";

  return {
    id: generateClientId(),
    name: fileName,
    relativePath,
    size: fileSize,
    mimeType,
    chunkSize: DEFAULT_TRANSFER_CHUNK_SIZE,
    totalChunks: Math.ceil(fileSize / DEFAULT_TRANSFER_CHUNK_SIZE),
    sha256,
    buffer
  };
}

export async function digestArrayBuffer(buffer, cryptoOptions) {
  const backend = await loadTransferCrypto(cryptoOptions);
  const input = ArrayBuffer.isView(buffer)
    ? new Uint8Array(buffer.buffer, buffer.byteOffset, buffer.byteLength)
    : new Uint8Array(buffer);
  const digest = await backend.digest(input);
  const bytes = new Uint8Array(digest);
  return Array.from(bytes, (value) => value.toString(16).padStart(2, "0")).join("");
}

export function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return "0 B";
  }

  const units = ["B", "KB", "MB", "GB", "TB"];
  let value = bytes;
  let unitIndex = 0;

  while (value >= 1024 && unitIndex < units.length - 1) {
    value /= 1024;
    unitIndex += 1;
  }

  const digits = unitIndex === 0 ? 0 : value >= 100 ? 0 : value >= 10 ? 1 : 2;
  return `${value.toFixed(digits)} ${units[unitIndex]}`;
}

export function formatSpeed(bytesPerSecond) {
  if (!Number.isFinite(bytesPerSecond) || bytesPerSecond <= 0) {
    return "0 B/s";
  }

  return `${formatBytes(bytesPerSecond)}/s`;
}

export function estimateRemainingSeconds(bytesTransferred, totalBytes, bytesPerSecond) {
  if (!Number.isFinite(bytesPerSecond) || bytesPerSecond <= 0) {
    return null;
  }

  const remaining = Math.max(0, totalBytes - bytesTransferred);
  return remaining / bytesPerSecond;
}

export function formatDuration(seconds) {
  if (!Number.isFinite(seconds) || seconds < 0) {
    return "--";
  }

  const rounded = Math.ceil(seconds);
  const hours = Math.floor(rounded / 3600);
  const minutes = Math.floor((rounded % 3600) / 60);
  const secs = rounded % 60;

  if (hours > 0) {
    return `${hours}h ${minutes}m`;
  }

  if (minutes > 0) {
    return `${minutes}m ${secs}s`;
  }

  return `${secs}s`;
}

export function buildTransferFingerprint(payload) {
  return JSON.stringify([
    payload.sha256 || "",
    payload.size || 0,
    normalizeTransferRelativePath(payload.relativePath, payload.name || "")
  ]);
}

export function canResumeIncomingTransfer(existingTransfer, manifest) {
  if (!existingTransfer || !manifest) {
    return false;
  }

  if (!Array.isArray(existingTransfer.receivedChunks) || existingTransfer.receivedChunks.length === 0) {
    return false;
  }

  return (
    existingTransfer.name === manifest.name &&
    normalizeTransferRelativePath(existingTransfer.relativePath, existingTransfer.name) ===
      normalizeTransferRelativePath(manifest.relativePath, manifest.name) &&
    existingTransfer.size === manifest.size &&
    existingTransfer.sha256 === manifest.sha256 &&
    existingTransfer.receivedBytes > 0 &&
    existingTransfer.receivedBytes < existingTransfer.size
  );
}

export function summarizeReceivedChunks(receivedChunks = [], totalSize = 0) {
  const receivedBytes = receivedChunks.reduce((sum, chunk) => sum + (chunk?.byteLength ?? 0), 0);

  return {
    resumeFromChunk: receivedChunks.length,
    receivedBytes: Math.min(receivedBytes, totalSize || receivedBytes)
  };
}

export function createIncomingTransfer(manifest) {
  return {
    id: manifest.transferId,
    name: manifest.name,
    relativePath: normalizeTransferRelativePath(manifest.relativePath, manifest.name),
    size: manifest.size,
    mimeType: manifest.mimeType,
    chunkSize: manifest.chunkSize,
    totalChunks: manifest.totalChunks,
    sha256: manifest.sha256,
    receivedBytes: 0,
    receivedChunks: [],
    downloadUrl: "",
    verified: false,
    status: "receiving"
  };
}

export function createTransferHistoryEntry(payload) {
  const completedAtMs = Number(payload.completedAtMs) || Date.now();

  return {
    id: payload.id,
    name: payload.name,
    relativePath: normalizeTransferRelativePath(payload.relativePath, payload.name),
    size: payload.size,
    mimeType: payload.mimeType || "application/octet-stream",
    direction: payload.direction,
    verified: Boolean(payload.verified),
    sha256: payload.sha256 || "",
    downloadUrl: payload.downloadUrl || "",
    savedPath: payload.savedPath || "",
    cachedLocally: Boolean(payload.cachedLocally),
    completedAtMs,
    completedAt: payload.completedAt || new Date(completedAtMs).toLocaleString()
  };
}
