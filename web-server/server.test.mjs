import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";

import { createWebTransferServer, loadServerConfig, parseListenTarget } from "./server.mjs";

function waitForWsMessage(ws, timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      cleanup();
      reject(new Error("timed out waiting for websocket message"));
    }, timeoutMs);

    const handleMessage = (event) => {
      cleanup();
      resolve(JSON.parse(String(event.data)));
    };

    const handleError = (event) => {
      cleanup();
      reject(new Error(`websocket error: ${event?.message || "unknown"}`));
    };

    const cleanup = () => {
      clearTimeout(timer);
      ws.removeEventListener("message", handleMessage);
      ws.removeEventListener("error", handleError);
    };

    ws.addEventListener("message", handleMessage);
    ws.addEventListener("error", handleError);
  });
}

function openWs(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    ws.addEventListener("open", () => resolve(ws), { once: true });
    ws.addEventListener("error", () => reject(new Error(`failed to connect ${url}`)), { once: true });
  });
}

test("parseListenTarget and loadServerConfig parse STUN, TURN, and room TTL env vars", () => {
  assert.deepEqual(parseListenTarget(":9090"), { host: "0.0.0.0", port: 9090 });
  assert.deepEqual(parseListenTarget("127.0.0.1:7777"), { host: "127.0.0.1", port: 7777 });

  const cfg = loadServerConfig({
    SIGNAL_ADDR: "127.0.0.1:8888",
    ICE_STUN_URLS: "stun:stun.example.com:3478",
    ICE_TURN_URLS: "turn:turn.example.com:3478?transport=udp,turn:turn.example.com:3478?transport=tcp",
    ICE_TURN_USERNAME: "demo-user",
    ICE_TURN_CREDENTIAL: "demo-pass",
    ROOM_TTL_MINUTES: "15"
  });

  assert.equal(cfg.host, "127.0.0.1");
  assert.equal(cfg.port, 8888);
  assert.equal(cfg.roomTtlMs, 15 * 60 * 1000);
  assert.deepEqual(cfg.iceServers, [
    {
      urls: ["stun:stun.example.com:3478"]
    },
    {
      urls: ["turn:turn.example.com:3478?transport=udp", "turn:turn.example.com:3478?transport=tcp"],
      username: "demo-user",
      credential: "demo-pass"
    }
  ]);
});

test("web transfer server serves static UI, API endpoints, and relays WebSocket room signaling", async (t) => {
  const tempDistDir = fs.mkdtempSync(path.join(os.tmpdir(), "p2p-web-dist-"));
  fs.mkdirSync(path.join(tempDistDir, "assets"), { recursive: true });
  fs.writeFileSync(path.join(tempDistDir, "index.html"), "<!doctype html><html><body>Web Transfer OK</body></html>");
  fs.writeFileSync(path.join(tempDistDir, "assets", "app.js"), "console.log('ok');");

  const server = createWebTransferServer({
    host: "127.0.0.1",
    port: 0,
    webDistDir: tempDistDir,
    iceServers: [
      { urls: ["stun:stun.example.com:3478"] },
      { urls: ["turn:turn.example.com:3478"], username: "u", credential: "p" }
    ],
    roomTtlMs: 60_000,
    expirySweepIntervalMs: 1000,
    logger: { error() {} }
  });

  const info = await server.start();
  t.after(async () => {
    await server.close();
    fs.rmSync(tempDistDir, { recursive: true, force: true });
  });

  const indexResp = await fetch(`${info.url}/?room=123456`);
  assert.equal(indexResp.status, 200);
  assert.match(await indexResp.text(), /Web Transfer OK/);

  const assetResp = await fetch(`${info.url}/assets/app.js`);
  assert.equal(assetResp.status, 200);
  assert.match(assetResp.headers.get("cache-control") || "", /immutable/);
  assert.equal(await assetResp.text(), "console.log('ok');");

  const missingAssetResp = await fetch(`${info.url}/assets/missing.js`);
  assert.equal(missingAssetResp.status, 404);

  const healthResp = await fetch(`${info.url}/health`);
  assert.deepEqual(await healthResp.json(), { status: "ok" });

  const versionResp = await fetch(`${info.url}/version`);
  assert.equal((await versionResp.json()).version, "web-node");

  const iceResp = await fetch(`${info.url}/ice-config`);
  const iceBody = await iceResp.json();
  assert.equal(iceBody.iceServers.length, 2);
  assert.equal(iceBody.iceServers[1].username, "u");

  const hostWs = await openWs(info.wsUrl);
  const guestWs = await openWs(info.wsUrl);
  t.after(() => {
    hostWs.close();
    guestWs.close();
  });

  const pingPromise = waitForWsMessage(hostWs);
  hostWs.send(JSON.stringify({ type: "ping", payload: {} }));
  assert.equal((await pingPromise).type, "pong");

  const createdPromise = waitForWsMessage(hostWs);
  hostWs.send(JSON.stringify({ type: "create_room", payload: { deviceName: "Browser A" } }));
  const created = await createdPromise;
  assert.equal(created.type, "room_created");
  assert.match(created.payload.roomId, /^\d{6}$/);

  const joinedPromise = waitForWsMessage(guestWs);
  const peerJoinedPromise = waitForWsMessage(hostWs);
  guestWs.send(JSON.stringify({ type: "join_room", payload: { roomId: created.payload.roomId } }));
  const joined = await joinedPromise;
  const peerJoined = await peerJoinedPromise;
  assert.equal(joined.type, "room_joined");
  assert.equal(joined.payload.roomId, created.payload.roomId);
  assert.equal(peerJoined.type, "peer_joined");

  const offerReceivedPromise = waitForWsMessage(guestWs);
  hostWs.send(JSON.stringify({ type: "offer", payload: { sdp: "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\n" } }));
  const offerMsg = await offerReceivedPromise;
  assert.equal(offerMsg.type, "offer");
  assert.match(offerMsg.payload.sdp, /^v=0/);

  const answerReceivedPromise = waitForWsMessage(hostWs);
  guestWs.send(JSON.stringify({ type: "answer", payload: { sdp: "v=0\r\na=answer\r\n" } }));
  const answerMsg = await answerReceivedPromise;
  assert.equal(answerMsg.type, "answer");
  assert.match(answerMsg.payload.sdp, /a=answer/);

  const peerLeftPromise = waitForWsMessage(hostWs);
  guestWs.close();
  const peerLeft = await peerLeftPromise;
  assert.equal(peerLeft.type, "peer_left");
  assert.equal(peerLeft.payload.roomClosed, true);
});
