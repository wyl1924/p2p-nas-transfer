import assert from "node:assert/strict";
import { EventEmitter, once } from "node:events";
import test from "node:test";

import { SecureChannel } from "./secureChannel.js";
import {
  TRANSFER_CONTROL_KINDS as kinds,
  buildTransferFingerprint,
  canResumeIncomingTransfer,
  createIncomingTransfer,
  createOutgoingTransfer,
  createPeerMessageHandler,
  createTransferHistoryEntry,
  digestArrayBuffer,
  estimateRemainingSeconds,
  formatBytes,
  formatDuration,
  formatSpeed,
  summarizeReceivedChunks
} from "./fileTransfer.js";

test("an ordered burst finishes decryption and verification before the next manifest", async () => {
  const sender = new SecureChannel();
  const receiver = new SecureChannel();
  const senderHello = await sender.createHelloPayload();
  await sender.acceptHelloPayload(await receiver.createHelloPayload());
  await receiver.acceptHelloPayload(senderHello);
  const chunks = [new Uint8Array(65536).fill(1), new Uint8Array(65536).fill(2), new Uint8Array([3])];
  const encrypted = await Promise.all(
    chunks.map((chunk, index) => sender.encryptChunk(chunk.buffer, { transferId: "a", chunkIndex: index + 1 }))
  );

  const events = [];
  const received = [];
  const receive = createPeerMessageHandler({
    isActive: () => true,
    onError: assert.fail,
    async onMessage(payload) {
      if (payload instanceof ArrayBuffer) {
        const chunk = await receiver.decryptChunk(payload, {
          transferId: "a",
          expectedChunkIndex: received.length + 1
        });
        received.push(chunk.buffer);
        events.push(chunk.chunkIndex);
      } else if (payload.kind === kinds.FILE_COMPLETE) {
        const buffer = await new Blob(received).arrayBuffer();
        events.push(await digestArrayBuffer(buffer));
      } else {
        await Promise.resolve();
        events.push(payload.transferId || payload.kind);
      }
    }
  });

  const burst = [
    { kind: kinds.FILE_MANIFEST, transferId: "a" },
    { kind: kinds.FILE_RESUME_ACK },
    ...encrypted,
    { kind: kinds.FILE_COMPLETE, transferId: "a" },
    { kind: kinds.FILE_MANIFEST, transferId: "b" }
  ];
  await Promise.all(burst.map(receive));
  const digest = await digestArrayBuffer(await new Blob(chunks).arrayBuffer());
  assert.deepEqual(events, ["a", kinds.FILE_RESUME_ACK, 1, 2, 3, digest, "b"]);
});

test("a pull awaiting resume does not block incoming files or the peer's resume request", async () => {
  const gate = new EventEmitter();
  const receive = createPeerMessageHandler({
    isActive: () => true,
    onError: assert.fail,
    async onMessage({ kind }) {
      if (kind === kinds.FILE_PULL_REQUEST) await once(gate, "resume");
      if (kind === kinds.FILE_MANIFEST) {
        gate.emit("started");
        await once(gate, "ready");
      }
      if (kind === kinds.FILE_RESUME_REQUEST) gate.emit("resume");
    }
  });

  const pull = receive({ kind: kinds.FILE_PULL_REQUEST });
  const started = once(gate, "started");
  const manifest = receive({ kind: kinds.FILE_MANIFEST });
  await started;
  assert.equal(gate.listenerCount("resume"), 1);
  await receive({ kind: kinds.FILE_RESUME_REQUEST });
  await pull;
  gate.emit("ready");
  await manifest;
});

test("a closed session skips pending messages and stale errors without delaying a new session", async () => {
  let active = true;
  const gate = new EventEmitter();
  const events = [];
  const old = createPeerMessageHandler({
    isActive: () => active,
    onError: assert.fail,
    async onMessage(payload, isActive) {
      events.push(payload);
      gate.emit("started");
      await once(gate, "finish");
      if (isActive()) events.push("stale write");
      throw new Error("stale decrypt");
    }
  });
  const started = once(gate, "started");
  const first = old("chunk");
  const queued = old("complete");
  await started;
  active = false;
  const next = createPeerMessageHandler({
    isActive: () => true,
    onMessage: (payload) => events.push(payload),
    onError: assert.fail
  });
  await next("manifest");
  gate.emit("finish");
  await Promise.all([first, queued]);
  assert.deepEqual(events, ["chunk", "manifest"]);
});

test("a failed message reports its error and releases the receive queue", async () => {
  const events = [];
  const receive = createPeerMessageHandler({
    isActive: () => true,
    onError: (error) => events.push(error.message),
    async onMessage(payload) {
      if (payload === "bad") throw new Error("invalid chunk");
      events.push(payload);
    }
  });
  await Promise.all([receive("bad"), receive("next")]);
  assert.deepEqual(events, ["invalid chunk", "next"]);
});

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
