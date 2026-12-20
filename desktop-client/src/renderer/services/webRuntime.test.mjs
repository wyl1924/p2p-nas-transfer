import assert from "node:assert/strict";
import test from "node:test";

import {
  buildWebRoomShareUrl,
  deriveSameOriginSignalUrl,
  extractRoomJoinParamsFromLocation,
  resolveWebSignalUrl,
  tryCopyText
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

test("HTTP invitations keep the host, port and path on public and private networks", () => {
  for (const host of ["drop.example.com", "203.0.113.8:8080", "192.168.1.2:8080", "[2001:db8::42]:8080"]) {
    const locationObj = new URL(`http://${host}/transfer/`);
    const signalUrl = resolveWebSignalUrl({ locationObj });
    assert.equal(signalUrl, `ws://${host}/ws`);
    const link = buildWebRoomShareUrl({ locationObj, signalUrl, roomId: "001234" });
    assert.equal(link, `http://${host}/transfer/?room=001234`);
    assert.deepEqual(extractRoomJoinParamsFromLocation(new URL(link)), { roomId: "001234", signalUrl: "" });
  }
});

test("an HTTP invitation preserves a separately configured WSS endpoint", () => {
  const signalUrl = "wss://signal.example.com/ws";
  const link = buildWebRoomShareUrl({
    locationObj: new URL("http://drop.example.com"),
    signalUrl,
    roomId: "123456"
  });
  assert.deepEqual(extractRoomJoinParamsFromLocation(new URL(link)), { roomId: "123456", signalUrl });
});

test("copying without the Clipboard API reports the actual result and removes the temporary field", async () => {
  let field;
  const documentObj = {
    createElement: () => ({ style: {}, select() {}, remove() { field = null; } }),
    body: { appendChild(element) { field = element; } },
    execCommand(command) { return command === "copy" && field.value === "123456"; }
  };
  const options = { navigatorObj: {}, documentObj };
  assert.equal(await tryCopyText("123456", options), true);
  assert.equal(field, null);
  documentObj.execCommand = () => false;
  assert.equal(await tryCopyText("123456", options), false);
  assert.equal(field, null);
  documentObj.execCommand = () => { throw new Error("denied"); };
  assert.equal(await tryCopyText("123456", options), false);
  assert.equal(field, null);
});

test("clipboard permission denial or unavailable copy support allows manual selection", async () => {
  const clipboard = { async writeText() { throw new Error("denied"); } };
  assert.equal(await tryCopyText("123456", { navigatorObj: { clipboard } }), false);
  assert.equal(await tryCopyText("123456", { navigatorObj: {}, documentObj: {} }), false);
});
