import assert from "node:assert/strict";
import test from "node:test";

import {
  clearPersistedOutgoingQueueEntries,
  loadPersistedOutgoingQueueEntries,
  persistOutgoingQueueEntries
} from "./outgoingQueueStore.js";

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

test("persistOutgoingQueueEntries only keeps resumable local files", () => {
  const previousStorage = globalThis.localStorage;
  globalThis.localStorage = createMockStorage();

  try {
    const persistedCount = persistOutgoingQueueEntries([
      {
        id: "queued-1",
        name: "demo.txt",
        relativePath: "docs/demo.txt",
        size: 12,
        mimeType: "text/plain",
        sourcePath: "/tmp/demo.txt",
        status: "queued",
        lastUpdatedAt: 100
      },
      {
        id: "done-1",
        name: "done.txt",
        relativePath: "done.txt",
        size: 8,
        sourcePath: "/tmp/done.txt",
        status: "completed"
      },
      {
        id: "missing-path",
        name: "skip.txt",
        relativePath: "skip.txt",
        size: 4,
        status: "queued"
      }
    ]);

    assert.equal(persistedCount, 1);
    assert.deepEqual(loadPersistedOutgoingQueueEntries(), [
      {
        id: "queued-1",
        name: "demo.txt",
        relativePath: "docs/demo.txt",
        size: 12,
        mimeType: "text/plain",
        sourcePath: "/tmp/demo.txt",
        status: "queued",
        error: "",
        lastUpdatedAt: 100,
        file: null
      }
    ]);
  } finally {
    globalThis.localStorage = previousStorage;
  }
});

test("loadPersistedOutgoingQueueEntries re-queues interrupted sends after restart", () => {
  const previousStorage = globalThis.localStorage;
  globalThis.localStorage = createMockStorage();

  try {
    persistOutgoingQueueEntries([
      {
        id: "sending-1",
        name: "movie.mp4",
        relativePath: "videos/movie.mp4",
        size: 1024,
        mimeType: "video/mp4",
        sourcePath: "/tmp/movie.mp4",
        status: "sending",
        lastUpdatedAt: 200
      },
      {
        id: "failed-1",
        name: "archive.zip",
        relativePath: "archives/archive.zip",
        size: 2048,
        mimeType: "application/zip",
        sourcePath: "/tmp/archive.zip",
        status: "failed",
        lastUpdatedAt: 300
      }
    ]);

    assert.deepEqual(loadPersistedOutgoingQueueEntries(), [
      {
        id: "sending-1",
        name: "movie.mp4",
        relativePath: "videos/movie.mp4",
        size: 1024,
        mimeType: "video/mp4",
        sourcePath: "/tmp/movie.mp4",
        status: "queued",
        error: "",
        lastUpdatedAt: 200,
        file: null
      },
      {
        id: "failed-1",
        name: "archive.zip",
        relativePath: "archives/archive.zip",
        size: 2048,
        mimeType: "application/zip",
        sourcePath: "/tmp/archive.zip",
        status: "queued",
        error: "",
        lastUpdatedAt: 300,
        file: null
      }
    ]);

    clearPersistedOutgoingQueueEntries();
    assert.deepEqual(loadPersistedOutgoingQueueEntries(), []);
  } finally {
    globalThis.localStorage = previousStorage;
  }
});
