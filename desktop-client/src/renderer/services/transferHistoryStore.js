const STORAGE_KEY = "p2p-transfer-history";
const MAX_HISTORY_ENTRIES = 20;

function supportsLocalStorage() {
  return typeof localStorage !== "undefined";
}

function normalizeHistoryEntry(entry = {}) {
  const id = String(entry.id ?? "").trim();
  const name = String(entry.name ?? "").trim();

  if (!id || !name) {
    return null;
  }

  const completedAtMs = Number(entry.completedAtMs) || Date.now();

  return {
    id,
    name,
    relativePath: String(entry.relativePath ?? name).trim() || name,
    size: Number(entry.size) || 0,
    mimeType: String(entry.mimeType || "application/octet-stream"),
    direction: String(entry.direction || "received"),
    verified: Boolean(entry.verified),
    sha256: String(entry.sha256 ?? ""),
    completedAtMs,
    completedAt: String(entry.completedAt || new Date(completedAtMs).toLocaleString()),
    savedPath: String(entry.savedPath ?? ""),
    cachedLocally: Boolean(entry.cachedLocally),
    downloadUrl: ""
  };
}

export function persistTransferHistoryEntries(entries = []) {
  if (!supportsLocalStorage()) {
    return 0;
  }

  const normalizedEntries = entries
    .map((entry) => normalizeHistoryEntry(entry))
    .filter(Boolean)
    .slice(0, MAX_HISTORY_ENTRIES);

  if (normalizedEntries.length === 0) {
    localStorage.removeItem(STORAGE_KEY);
    return 0;
  }

  localStorage.setItem(STORAGE_KEY, JSON.stringify(normalizedEntries));
  return normalizedEntries.length;
}

export function loadPersistedTransferHistoryEntries() {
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

    return parsed
      .map((entry) => normalizeHistoryEntry(entry))
      .filter(Boolean)
      .slice(0, MAX_HISTORY_ENTRIES);
  } catch {
    return [];
  }
}

export function clearPersistedTransferHistoryEntries() {
  if (!supportsLocalStorage()) {
    return;
  }

  localStorage.removeItem(STORAGE_KEY);
}
