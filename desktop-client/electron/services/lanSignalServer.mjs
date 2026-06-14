import http from "node:http";
import { EventEmitter } from "node:events";

import { LAN_SIGNAL_TIMEOUT_MS } from "@p2p/shared-protocol";

export class LanSignalServer extends EventEmitter {
  constructor() {
    super();
    this.server = null;
    this.port = null;
    this.receiverSession = null;
    this.pendingRequests = new Map();
  }

  setReceiverSession(session) {
    this.receiverSession = session
      ? {
          pairingToken: session.pairingToken,
          pairingCode: session.pairingCode,
          expiresAt: Number(session.expiresAt) || 0
        }
      : null;
  }

  getReceiverSession() {
    return this.receiverSession
      ? {
          ...this.receiverSession
        }
      : null;
  }

  async start() {
    if (this.server) {
      return this.port;
    }

    this.server = http.createServer((request, response) => {
      void this.handleRequest(request, response);
    });

    await new Promise((resolve, reject) => {
      this.server.once("error", reject);
      this.server.listen(0, "0.0.0.0", () => resolve());
    });

    const address = this.server.address();
    if (!address || typeof address === "string") {
      throw new Error("failed to resolve LAN signaling port");
    }

    this.port = address.port;
    return this.port;
  }

  async stop() {
    if (!this.server) {
      this.receiverSession = null;
      return;
    }

    for (const [requestId, entry] of this.pendingRequests.entries()) {
      clearTimeout(entry.timeoutId);
      entry.reject(new Error("signal server stopped"));
      this.pendingRequests.delete(requestId);
    }

    const server = this.server;
    this.server = null;
    this.port = null;
    this.receiverSession = null;

    await new Promise((resolve) => {
      server.close(() => resolve());
    });
  }

  async respond(requestId, responsePayload) {
    const entry = this.pendingRequests.get(requestId);
    if (!entry) {
      return false;
    }

    clearTimeout(entry.timeoutId);
    this.pendingRequests.delete(requestId);
    entry.resolve(responsePayload);

    return true;
  }

  async handleRequest(request, response) {
    response.setHeader("Access-Control-Allow-Origin", "*");
    response.setHeader("Access-Control-Allow-Headers", "Content-Type");
    response.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");

    if (request.method === "OPTIONS") {
      response.writeHead(204);
      response.end();
      return;
    }

    const url = new URL(request.url ?? "/", "http://127.0.0.1");

    if (request.method === "GET" && url.pathname === "/health") {
      response.writeHead(200, { "Content-Type": "application/json" });
      response.end(JSON.stringify({ status: "ok" }));
      return;
    }

    if (request.method !== "POST" || url.pathname !== "/pair/offer") {
      response.writeHead(404, { "Content-Type": "application/json" });
      response.end(JSON.stringify({ error: "not_found" }));
      return;
    }

    const receiverSession = this.getReceiverSession();

    if (!receiverSession) {
      response.writeHead(503, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "receiver_inactive",
          message: "当前设备未开启局域网接收。"
        })
      );
      return;
    }

    if (receiverSession.expiresAt > 0 && receiverSession.expiresAt <= Date.now()) {
      response.writeHead(410, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "pairing_expired",
          message: "当前局域网配对口令已过期，请等待对端刷新后重试。"
        })
      );
      return;
    }

    if (url.searchParams.get("token") !== receiverSession.pairingToken) {
      response.writeHead(403, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "invalid_pairing_token",
          message: "当前局域网配对令牌无效，请从附近设备列表重新发起连接。"
        })
      );
      return;
    }

    if (url.searchParams.get("code") !== receiverSession.pairingCode) {
      response.writeHead(403, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "invalid_pairing_code",
          message: "局域网配对码已变化，请重新选择对端设备。"
        })
      );
      return;
    }

    if (this.pendingRequests.size > 0) {
      response.writeHead(409, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "receiver_busy",
          message: "当前设备正在处理另一条局域网连接，请稍后再试。"
        })
      );
      return;
    }

    const body = await readJSONBody(request);
    const requestId = body.requestId;

    if (!requestId || body.type !== "offer" || typeof body.sdp !== "string") {
      response.writeHead(400, { "Content-Type": "application/json" });
      response.end(JSON.stringify({ error: "invalid_offer_payload" }));
      return;
    }

    const answerPromise = new Promise((resolve, reject) => {
      const timeoutId = setTimeout(() => {
        this.pendingRequests.delete(requestId);
        reject(new Error("lan signaling timed out"));
      }, LAN_SIGNAL_TIMEOUT_MS);

      this.pendingRequests.set(requestId, {
        resolve,
        reject,
        timeoutId
      });
    });

    this.emit("signal-request", {
      requestId,
      offer: body,
      remoteAddress: request.socket.remoteAddress ?? ""
    });

    try {
      const answer = await answerPromise;
      response.writeHead(200, { "Content-Type": "application/json" });
      response.end(JSON.stringify(answer));
    } catch (error) {
      response.writeHead(504, { "Content-Type": "application/json" });
      response.end(
        JSON.stringify({
          error: "timeout",
          message: error instanceof Error ? error.message : "LAN signaling timed out"
        })
      );
    }
  }
}

async function readJSONBody(request) {
  const chunks = [];

  for await (const chunk of request) {
    chunks.push(chunk);
  }

  if (chunks.length === 0) {
    return {};
  }

  return JSON.parse(Buffer.concat(chunks).toString("utf8"));
}
