import assert from "node:assert/strict";
import test from "node:test";

import {
  buildWebRoomShareUrl,
  deriveSameOriginSignalUrl,
  extractRoomJoinParamsFromLocation,
  isSecureCryptoContext,
  resolveWebSignalUrl
} from "./webRuntime.js";

test("resolveWebSignalUrl derives ws or wss endpoint from current browser location", () => {
  assert.equal(
    resolveWebSignalUrl({
      locationObj: { protocol: "https:", host: "drop.example.com" }
    }),
    "wss://drop.example.com/ws"
  );
  assert.equal(
    resolveWebSignalUrl({
      locationObj: { protocol: "http:", host: "127.0.0.1:8080" }
    }),
    "ws://127.0.0.1:8080/ws"
  );
  assert.equal(
    resolveWebSignalUrl({
      locationObj: { protocol: "https:", host: "drop.example.com" },
      envSignalUrl: "https://signal.other.com/ws"
    }),
    "wss://signal.other.com/ws"
  );
  assert.equal(
    resolveWebSignalUrl({
      locationObj: { protocol: "file:", host: "" }
    }),
    "ws://127.0.0.1:8080/ws"
  );
});

test("buildWebRoomShareUrl creates clean same-origin links and includes custom signal when different", () => {
  const locationObj = {
    protocol: "https:",
    host: "drop.example.com",
    pathname: "/"
  };

  assert.equal(
    buildWebRoomShareUrl({
      locationObj,
      roomId: "123456",
      signalUrl: "wss://drop.example.com/ws"
    }),
    "https://drop.example.com/?room=123456"
  );

  assert.equal(
    buildWebRoomShareUrl({
      locationObj,
      roomId: "123456",
      signalUrl: "wss://custom-signal.example.com/ws"
    }),
    "https://drop.example.com/?room=123456&signal=wss%3A%2F%2Fcustom-signal.example.com%2Fws"
  );

  assert.equal(deriveSameOriginSignalUrl(locationObj), "wss://drop.example.com/ws");
});

test("extractRoomJoinParamsFromLocation validates room code and optional signal URL", () => {
  assert.deepEqual(
    extractRoomJoinParamsFromLocation({
      search: "?room=987654"
    }),
    {
      roomId: "987654",
      signalUrl: ""
    }
  );

  assert.deepEqual(
    extractRoomJoinParamsFromLocation({
      search: "?room=987654&signal=https%3A%2F%2Fsig.example.com%2Fws"
    }),
    {
      roomId: "987654",
      signalUrl: "wss://sig.example.com/ws"
    }
  );

  assert.deepEqual(
    extractRoomJoinParamsFromLocation({
      search: "?room=invalid"
    }),
    {
      roomId: "",
      signalUrl: ""
    }
  );
});

test("isSecureCryptoContext detects missing Web Crypto subtle support", () => {
  assert.equal(isSecureCryptoContext({ cryptoObj: { subtle: {} }, isSecureContext: true }), true);
  assert.equal(isSecureCryptoContext({ cryptoObj: {}, isSecureContext: true }), false);
  assert.equal(isSecureCryptoContext({ cryptoObj: { subtle: {} }, isSecureContext: false }), false);
});
