import assert from "node:assert/strict";
import test from "node:test";

import {
  RECEIVED_FILE_CACHE_MAX_BYTES,
  canPersistReceivedFileLocally,
  deletePersistedReceivedFile,
  loadPersistedReceivedFile,
  persistReceivedFile,
  prunePersistedReceivedFiles
} from "./receivedFileStore.js";

test("canPersistReceivedFileLocally enforces the received-file cache size limit", () => {
  assert.equal(canPersistReceivedFileLocally({ size: 0 }), false);
  assert.equal(canPersistReceivedFileLocally({ size: 1024 }), true);
  assert.equal(canPersistReceivedFileLocally({ size: RECEIVED_FILE_CACHE_MAX_BYTES }), true);
  assert.equal(canPersistReceivedFileLocally({ size: RECEIVED_FILE_CACHE_MAX_BYTES + 1 }), false);
});

test("received-file cache APIs degrade safely when IndexedDB is unavailable", async () => {
  const payload = {
    id: "received-1",
    name: "photo.png",
    relativePath: "album/photo.png",
    size: 1024,
    mimeType: "image/png"
  };
  const buffer = new Uint8Array([1, 2, 3, 4]).buffer;

  assert.equal(await persistReceivedFile(payload, buffer), false);
  assert.equal(await loadPersistedReceivedFile(payload.id), null);
  assert.equal(await deletePersistedReceivedFile(payload.id), false);
  assert.equal(await prunePersistedReceivedFiles([payload.id]), 0);
});
