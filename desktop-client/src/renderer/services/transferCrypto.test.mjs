import assert from "node:assert/strict";
import { test } from "node:test";
import { digestArrayBuffer } from "./fileTransfer.js";
import { SecureChannel } from "./secureChannel.js";
import { canUseTransferCrypto, loadTransferCrypto } from "./transferCrypto.js";

// Non-localhost HTTP exposes secure randomness but no SubtleCrypto.
const http = {
  protocol: "http:",
  cryptoObj: { getRandomValues: globalThis.crypto.getRandomValues.bind(globalThis.crypto) }
};

test("only HTTP can use the compatibility backend, and secure randomness is required", async () => {
  assert.equal(canUseTransferCrypto(http), true);
  for (const options of [
    { ...http, protocol: "https:" },
    { ...http, protocol: "file:" },
    { ...http, cryptoObj: {} },
    { ...http, cryptoObj: null }
  ]) {
    assert.equal(canUseTransferCrypto(options), false);
    await assert.rejects(loadTransferCrypto(options), /浏览器不支持文件加密/);
  }
});

test("HTTP localhost uses native Web Crypto when available and propagates its errors", async () => {
  const subtle = { async digest() { throw new Error("native digest failed"); } };
  const localhost = { protocol: "http:", cryptoObj: { ...http.cryptoObj, subtle } };
  await assert.rejects(digestArrayBuffer(new ArrayBuffer(0), localhost), /native digest failed/);
});

test("HTTP SHA-256 matches Web Crypto for empty files and views spanning multiple blocks", async () => {
  const bytes = new Uint8Array(4 * 1024 * 1024 + 29).fill(67);
  bytes[0] = 1;
  bytes[bytes.length - 1] = 2;
  for (const input of [new ArrayBuffer(0), bytes.subarray(1, -1), bytes.buffer]) {
    assert.equal(await digestArrayBuffer(input, http), await digestArrayBuffer(input));
  }
});

for (const [name, peerOptions] of [["HTTP", http], ["Web Crypto", undefined]]) {
  test(`HTTP and ${name} interoperate in both directions and reject modified chunks`, async () => {
    const a = new SecureChannel(http);
    const b = new SecureChannel(peerOptions);
    const [helloA, helloB] = await Promise.all([a.createHelloPayload(), b.createHelloPayload()]);
    await Promise.all([a.acceptHelloPayload(helloB), b.acceptHelloPayload(helloA)]);
    assert.ok(a.isReady() && b.isReady());
    const transferId = "http-transfer";
    for (const [sender, receiver] of [[a, b], [b, a]]) {
      const bytes = new Uint8Array(65548).fill(39).subarray(5);
      const frame = await sender.encryptChunk(bytes, { transferId, chunkIndex: 2 });
      const result = await receiver.decryptChunk(frame, { transferId, expectedChunkIndex: 2 });
      assert.deepEqual(new Uint8Array(result.buffer), bytes);
      await assert.rejects(receiver.decryptChunk(frame, { transferId: "other" }));
      new Uint8Array(frame)[frame.byteLength - 1] ^= 1;
      await assert.rejects(receiver.decryptChunk(frame, { transferId }));
    }
    a.reset();
    b.reset();
    assert.ok(!a.isReady() && !b.isReady());
  });
}

test("HTTP rejects a malformed handshake without enabling file transfer", async () => {
  const channel = new SecureChannel(http);
  const hello = await channel.createHelloPayload();
  await assert.rejects(channel.acceptHelloPayload({ ...hello, publicKey: "BAE=" }));
  assert.equal(channel.isReady(), false);
});
