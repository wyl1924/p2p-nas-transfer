import assert from "node:assert/strict";
import test from "node:test";

import { SECURE_CHANNEL_ALGORITHM, SecureChannel } from "./secureChannel.js";

test("secure channels derive the same AES-GCM session and round-trip encrypted chunks", async () => {
  const alice = new SecureChannel();
  const bob = new SecureChannel();

  const aliceHello = await alice.createHelloPayload();
  const bobHello = await bob.createHelloPayload();

  assert.equal(aliceHello.algorithm, SECURE_CHANNEL_ALGORITHM);
  assert.equal(bobHello.algorithm, SECURE_CHANNEL_ALGORITHM);

  await alice.acceptHelloPayload(bobHello);
  await bob.acceptHelloPayload(aliceHello);

  const plainChunk = new TextEncoder().encode("secure p2p chunk payload").buffer;
  const encryptedChunk = await alice.encryptChunk(plainChunk, {
    transferId: "transfer-1",
    chunkIndex: 3
  });
  const decryptedChunk = await bob.decryptChunk(encryptedChunk, {
    transferId: "transfer-1",
    expectedChunkIndex: 3
  });

  assert.equal(decryptedChunk.chunkIndex, 3);
  assert.equal(new TextDecoder().decode(decryptedChunk.buffer), "secure p2p chunk payload");
});

test("secure channel rejects encrypted chunks when the expected sequence number does not match", async () => {
  const sender = new SecureChannel();
  const receiver = new SecureChannel();

  const senderHello = await sender.createHelloPayload();
  const receiverHello = await receiver.createHelloPayload();
  await sender.acceptHelloPayload(receiverHello);
  await receiver.acceptHelloPayload(senderHello);

  const encryptedChunk = await sender.encryptChunk(new Uint8Array([1, 2, 3]).buffer, {
    transferId: "transfer-2",
    chunkIndex: 2
  });

  await assert.rejects(
    () =>
      receiver.decryptChunk(encryptedChunk, {
        transferId: "transfer-2",
        expectedChunkIndex: 1
      }),
    /分片序号异常/
  );
});

test("secure channel rejects decryption when transfer metadata changes", async () => {
  const sender = new SecureChannel();
  const receiver = new SecureChannel();

  const senderHello = await sender.createHelloPayload();
  const receiverHello = await receiver.createHelloPayload();
  await sender.acceptHelloPayload(receiverHello);
  await receiver.acceptHelloPayload(senderHello);

  const encryptedChunk = await sender.encryptChunk(new Uint8Array([9, 8, 7]).buffer, {
    transferId: "transfer-3",
    chunkIndex: 1
  });

  await assert.rejects(
    () =>
      receiver.decryptChunk(encryptedChunk, {
        transferId: "transfer-other",
        expectedChunkIndex: 1
      }),
    /The operation failed|operation-specific reason|provided data is too small|decrypt/
  );
});

test("concurrent local and remote hellos use the same local key pair", async () => {
  const desktop = new SecureChannel();
  const web = new SecureChannel();
  const desktopHello = await desktop.createHelloPayload();
  const [webHello] = await Promise.all([
    web.createHelloPayload(),
    web.acceptHelloPayload(desktopHello)
  ]);
  assert.deepEqual(await web.createHelloPayload(), webHello);
  await desktop.acceptHelloPayload(webHello);
  const plaintext = new Uint8Array([1, 2, 3]);
  const frame = await desktop.encryptChunk(plaintext, { transferId: "shared", chunkIndex: 1 });
  const result = await web.decryptChunk(frame, { transferId: "shared", expectedChunkIndex: 1 });
  assert.deepEqual(new Uint8Array(result.buffer), plaintext);
});
