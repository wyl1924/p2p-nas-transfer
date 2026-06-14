import assert from "node:assert/strict";
import test from "node:test";

import {
  buildTransferFingerprint,
  canResumeIncomingTransfer,
  createIncomingTransfer,
  createOutgoingTransfer,
  createTransferHistoryEntry,
  digestArrayBuffer,
  estimateRemainingSeconds,
  formatBytes,
  formatDuration,
  formatSpeed,
  summarizeReceivedChunks
} from "./fileTransfer.js";

test("formatBytes renders readable file sizes", () => {
  assert.equal(formatBytes(0), "0 B");
  assert.equal(formatBytes(1024), "1.00 KB");
  assert.equal(formatBytes(5 * 1024 * 1024), "5.00 MB");
});

test("progress helpers render speed and ETA metadata", () => {
  assert.equal(formatSpeed(2048), "2.00 KB/s");
  assert.equal(formatDuration(5), "5s");
  assert.equal(formatDuration(65), "1m 5s");
  assert.equal(estimateRemainingSeconds(1024, 4096, 1024), 3);
});

test("createIncomingTransfer initializes a receiving transfer", () => {
  const transfer = createIncomingTransfer({
    transferId: "t-1",
    name: "photo.png",
    relativePath: "album/photo.png",
    size: 2048,
    mimeType: "image/png",
    chunkSize: 1024,
    totalChunks: 2,
    sha256: "abc"
  });

  assert.equal(transfer.id, "t-1");
  assert.equal(transfer.name, "photo.png");
  assert.equal(transfer.relativePath, "album/photo.png");
  assert.equal(transfer.status, "receiving");
  assert.equal(transfer.receivedBytes, 0);
  assert.deepEqual(transfer.receivedChunks, []);
});

test("createTransferHistoryEntry preserves mime type and saved-path metadata", () => {
  const entry = createTransferHistoryEntry({
    id: "history-1",
    name: "archive.zip",
    relativePath: "exports/archive.zip",
    size: 4096,
    mimeType: "application/zip",
    direction: "received",
    verified: true,
    sha256: "abc",
    completedAtMs: 1718236800000,
    savedPath: "/tmp/archive.zip",
    cachedLocally: true
  });

  assert.equal(entry.mimeType, "application/zip");
  assert.equal(entry.direction, "received");
  assert.equal(entry.relativePath, "exports/archive.zip");
  assert.equal(entry.savedPath, "/tmp/archive.zip");
  assert.equal(entry.cachedLocally, true);
  assert.equal(entry.completedAtMs, 1718236800000);
});

test("resume helpers identify resumable transfers and chunk offsets", () => {
  const manifest = {
    transferId: "transfer-1",
    name: "movie.mp4",
    relativePath: "videos/movie.mp4",
    size: 10,
    mimeType: "video/mp4",
    chunkSize: 4,
    totalChunks: 3,
    sha256: "hash-1"
  };
  const transfer = createIncomingTransfer(manifest);
  transfer.receivedChunks = [new Uint8Array([1, 2, 3, 4]).buffer, new Uint8Array([5, 6, 7]).buffer];
  transfer.receivedBytes = 7;

  assert.equal(buildTransferFingerprint(manifest), JSON.stringify(["hash-1", 10, "videos/movie.mp4"]));
  assert.equal(canResumeIncomingTransfer(transfer, manifest), true);
  assert.deepEqual(summarizeReceivedChunks(transfer.receivedChunks, transfer.size), {
    resumeFromChunk: 2,
    receivedBytes: 7
  });
});

test("digestArrayBuffer returns a deterministic SHA-256 hex string", async () => {
  const buffer = new TextEncoder().encode("hello world").buffer;
  const digest = await digestArrayBuffer(buffer);

  assert.equal(digest, "b94d27b9934d3e08a52e52d7da7dabfac484efe37a5380ee9088f7ace2efcde9");
});

test("createOutgoingTransfer computes metadata and hash", async () => {
  const file = new File([new TextEncoder().encode("p2p file transfer")], "demo.txt", {
    type: "text/plain"
  });
  Object.defineProperty(file, "webkitRelativePath", {
    configurable: true,
    value: "docs/demo.txt"
  });

  const transfer = await createOutgoingTransfer(file);

  assert.equal(transfer.name, "demo.txt");
  assert.equal(transfer.relativePath, "docs/demo.txt");
  assert.equal(transfer.size, file.size);
  assert.equal(transfer.mimeType, "text/plain");
  assert.equal(transfer.totalChunks, 1);
  assert.equal(transfer.buffer.byteLength, file.size);
  assert.equal(typeof transfer.sha256, "string");
  assert.equal(transfer.sha256.length, 64);
});

test("createOutgoingTransfer supports restored buffer sources", async () => {
  const buffer = new TextEncoder().encode("restored from local path").buffer;

  const transfer = await createOutgoingTransfer(
    {
      name: "resume.bin"
    },
    {
      buffer,
      size: buffer.byteLength,
      mimeType: "application/octet-stream",
      relativePath: "backups/resume.bin"
    }
  );

  assert.equal(transfer.name, "resume.bin");
  assert.equal(transfer.relativePath, "backups/resume.bin");
  assert.equal(transfer.size, buffer.byteLength);
  assert.equal(transfer.mimeType, "application/octet-stream");
  assert.equal(transfer.buffer.byteLength, buffer.byteLength);
  assert.equal(transfer.totalChunks, 1);
});

test("resume helpers treat identical files in different folders as distinct transfers", () => {
  const manifest = {
    transferId: "transfer-2",
    name: "report.pdf",
    relativePath: "team-a/report.pdf",
    size: 12,
    mimeType: "application/pdf",
    chunkSize: 4,
    totalChunks: 3,
    sha256: "hash-2"
  };
  const transfer = createIncomingTransfer({
    ...manifest,
    relativePath: "team-b/report.pdf"
  });

  transfer.receivedChunks = [new Uint8Array([1, 2, 3, 4]).buffer];
  transfer.receivedBytes = 4;

  assert.equal(canResumeIncomingTransfer(transfer, manifest), false);
});
