import assert from "node:assert/strict";
import test from "node:test";

import {
  clearPersistedTransferHistoryEntries,
  loadPersistedTransferHistoryEntries,
  persistTransferHistoryEntries
} from "./transferHistoryStore.js";

function createMockStorage() {
  const values = new Map();

  return {
    getItem(key) {
      return values.has(key) ? values.get(key) : null;
    },
    setItem(key, value) {
      values.set(key, String(value));
    },
    removeItem(key) {
      values.delete(key);
    }
  };
}

test("persistTransferHistoryEntries stores the latest normalized history records", () => {
  const previousStorage = globalThis.localStorage;
  globalThis.localStorage = createMockStorage();

  try {
    const persistedCount = persistTransferHistoryEntries([
      {
        id: "received-1",
        name: "photo.png",
        relativePath: "album/photo.png",
        size: 5120,
        mimeType: "image/png",
        direction: "received",
        verified: true,
        sha256: "hash-1",
        completedAtMs: 1000,
        completedAt: "2026/6/13 10:00:00",
        savedPath: "/tmp/photo.png",
        cachedLocally: true,
        downloadUrl: "blob:ignored"
      },
      {
        id: "sent-1",
        name: "report.pdf",
        relativePath: "docs/report.pdf",
        size: 2048,
        direction: "sent",
        verified: true,
        sha256: "hash-2",
        completedAtMs: 2000
      },
      {
        id: "",
        name: "invalid.bin"
      }
    ]);

    assert.equal(persistedCount, 2);
    assert.deepEqual(loadPersistedTransferHistoryEntries(), [
      {
        id: "received-1",
        name: "photo.png",
        relativePath: "album/photo.png",
        size: 5120,
        mimeType: "image/png",
        direction: "received",
        verified: true,
        sha256: "hash-1",
        completedAtMs: 1000,
        completedAt: "2026/6/13 10:00:00",
        savedPath: "/tmp/photo.png",
        cachedLocally: true,
        downloadUrl: ""
      },
      {
        id: "sent-1",
        name: "report.pdf",
        relativePath: "docs/report.pdf",
        size: 2048,
        mimeType: "application/octet-stream",
        direction: "sent",
        verified: true,
        sha256: "hash-2",
        completedAtMs: 2000,
        completedAt: new Date(2000).toLocaleString(),
        savedPath: "",
        cachedLocally: false,
        downloadUrl: ""
      }
    ]);
  } finally {
    globalThis.localStorage = previousStorage;
  }
});

test("clearPersistedTransferHistoryEntries removes stored transfer history", () => {
  const previousStorage = globalThis.localStorage;
  globalThis.localStorage = createMockStorage();

  try {
    persistTransferHistoryEntries([
      {
        id: "history-1",
        name: "archive.zip",
        relativePath: "archive.zip",
        size: 1024,
        direction: "received",
        completedAtMs: 3000
      }
    ]);

    clearPersistedTransferHistoryEntries();
    assert.deepEqual(loadPersistedTransferHistoryEntries(), []);
  } finally {
    globalThis.localStorage = previousStorage;
  }
});
