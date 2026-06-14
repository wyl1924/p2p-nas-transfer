import test from "node:test";
import assert from "node:assert/strict";

import { MAX_QR_PAYLOAD_BYTES, createQrCodeMatrix, createQrCodeSvg } from "./qrCode.js";

test("createQrCodeMatrix returns a square boolean matrix", () => {
  const matrix = createQrCodeMatrix("p2p://join?room=123456&signal=ws%3A%2F%2F127.0.0.1%3A8080%2Fws");

  assert.ok(Array.isArray(matrix));
  assert.ok(matrix.length >= 21);
  assert.equal(matrix.length, matrix[0].length);
  assert.equal(typeof matrix[0][0], "boolean");
  assert.ok(matrix.some((row) => row.some(Boolean)));
});

test("createQrCodeSvg renders svg markup", () => {
  const svg = createQrCodeSvg("p2p://join?room=654321&signal=wss%3A%2F%2Fexample.com%2Fws");

  assert.match(svg, /^<svg[\s\S]+<\/svg>$/);
  assert.match(svg, /viewBox="0 0 \d+ \d+"/);
  assert.match(svg, /<path d="M/);
});

test("createQrCodeSvg rejects payloads that exceed supported capacity", () => {
  const payload = "a".repeat(MAX_QR_PAYLOAD_BYTES + 1);

  assert.throws(() => createQrCodeSvg(payload), /二维码仅支持最多/);
});
