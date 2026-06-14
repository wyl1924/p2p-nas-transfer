import { normalizeTransferRelativePath } from "@p2p/shared-protocol";

const STORAGE_KEY = "p2p-outgoing-queue";
const PERSISTABLE_STATUSES = new Set(["queued", "hashing", "negotiating", "sending", "failed"]);

function supportsLocalStorage() {
  return typeof localStorage !== "undefined";
}

function normalizeSourcePath(value) {
  const sourcePath = String(value ?? "").trim();
  return sourcePath || "";
}

function toPersistedQueueEntry(entry) {
  if (!entry || typeof entry.name !== "string" || entry.name.length === 0) {
    return null;
  }

  if (!PERSISTABLE_STATUSES.has(entry.status)) {
    return null;
  }

  const sourcePath = normalizeSourcePath(entry.sourcePath ?? entry.file?.path);
  if (!sourcePath) {
    return null;
  }

  return {
    id: String(entry.id ?? ""),
    name: entry.name,
    relativePath: normalizeTransferRelativePath(entry.relativePath, entry.name),
    size: Number(entry.size) || 0,
    mimeType: entry.mimeType || entry.file?.type || "application/octet-stream",
    sourcePath,
    lastUpdatedAt: Number(entry.lastUpdatedAt) || Date.now()
  };
}

function normalizePersistedQueueEntry(entry, fallbackIndex) {
  if (!entry || typeof entry.name !== "string" || entry.name.length === 0) {
    return null;
  }

  const sourcePath = normalizeSourcePath(entry.sourcePath);
  if (!sourcePath) {
    return null;
  }

  return {
    id: String(entry.id || `restored-${fallbackIndex}`),
    name: entry.name,
    relativePath: normalizeTransferRelativePath(entry.relativePath, entry.name),
    size: Number(entry.size) || 0,
    mimeType: entry.mimeType || "application/octet-stream",
    sourcePath,
    status: "queued",
    error: "",
    lastUpdatedAt: Number(entry.lastUpdatedAt) || Date.now(),
    file: null
  };
}

export function persistOutgoingQueueEntries(entries = []) {
  if (!supportsLocalStorage()) {
    return 0;
  }

  const persistedEntries = entries.map(toPersistedQueueEntry).filter(Boolean);

  if (persistedEntries.length === 0) {
    localStorage.removeItem(STORAGE_KEY);
    return 0;
  }

  localStorage.setItem(STORAGE_KEY, JSON.stringify(persistedEntries));
  return persistedEntries.length;
}

export function loadPersistedOutgoingQueueEntries() {
  if (!supportsLocalStorage()) {
    return [];
  }

  const raw = localStorage.getItem(STORAGE_KEY);
  if (!raw) {
    return [];
  }

  try {
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) {
      return [];
    }

    return parsed.map(normalizePersistedQueueEntry).filter(Boolean);
  } catch {
    return [];
  }
}

export function clearPersistedOutgoingQueueEntries() {
  if (!supportsLocalStorage()) {
    return false;
  }

  localStorage.removeItem(STORAGE_KEY);
  return true;
}
