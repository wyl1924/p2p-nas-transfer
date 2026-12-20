import crypto from "node:crypto";
import fs from "node:fs";
import http from "node:http";
import https from "node:https";
import path from "node:path";
import { fileURLToPath } from "node:url";

import {
  DEFAULT_STUN_URLS,
  MESSAGE_TYPES,
  assertEnvelope,
  createEnvelope,
  isValidRoomCode,
  normalizeRoomCode
} from "../packages/shared-protocol/src/index.js";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const REPO_ROOT = path.resolve(__dirname, "..");

const WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
const MAX_WS_PAYLOAD_BYTES = 1024 * 1024;
const SERVER_VERSION = process.env.SIGNAL_VERSION || "web-node";

const MIME_TYPES = Object.freeze({
  ".html": "text/html; charset=utf-8",
  ".js": "application/javascript; charset=utf-8",
  ".mjs": "application/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".jpeg": "image/jpeg",
  ".gif": "image/gif",
  ".webp": "image/webp",
  ".ico": "image/x-icon",
  ".woff": "font/woff",
  ".woff2": "font/woff2",
  ".txt": "text/plain; charset=utf-8",
  ".map": "application/json; charset=utf-8"
});

function splitCsv(rawValue) {
  return String(rawValue ?? "")
    .split(",")
    .map((item) => item.trim())
    .filter(Boolean);
}

export function parseListenTarget(rawAddr, fallbackPort = 8080) {
  const value = String(rawAddr ?? "").trim();
  if (!value) {
    return {
      host: "0.0.0.0",
      port: Number(fallbackPort) || 8080
    };
  }

  if (/^\d+$/.test(value)) {
    return {
      host: "0.0.0.0",
      port: Number(value)
    };
  }

  const lastColonIndex = value.lastIndexOf(":");
  if (lastColonIndex === -1) {
    return {
      host: value,
      port: Number(fallbackPort) || 8080
    };
  }

  const hostPart = value.slice(0, lastColonIndex).trim().replace(/^\[|\]$/g, "");
  const portPart = Number(value.slice(lastColonIndex + 1).trim());

  return {
    host: hostPart || "0.0.0.0",
    port: Number.isInteger(portPart) && portPart >= 0 ? portPart : Number(fallbackPort) || 8080
  };
}

export function resolveWebDistDir(explicitDir = "") {
  const candidates = explicitDir
    ? [explicitDir]
    : [
        path.join(REPO_ROOT, "desktop-client", "dist"),
        path.join(process.cwd(), "web"),
        path.join(process.cwd(), "desktop-client", "dist")
      ];

  for (const candidate of candidates) {
    const resolved = path.resolve(candidate);
    const indexPath = path.join(resolved, "index.html");
    try {
      if (fs.statSync(indexPath).isFile()) {
        return resolved;
      }
    } catch {
      // Ignore missing candidates
    }
  }

  return "";
}

export function loadServerConfig(env = process.env) {
  const listen = parseListenTarget(env.SIGNAL_ADDR, env.PORT || 8080);

  const stunUrls = splitCsv(env.ICE_STUN_URLS);
  const iceServers = [
    {
      urls: stunUrls.length > 0 ? stunUrls : [...DEFAULT_STUN_URLS]
    }
  ];

  const turnUrls = splitCsv(env.ICE_TURN_URLS);
  if (turnUrls.length > 0) {
    const turnServer = {
      urls: turnUrls
    };
    const username = String(env.ICE_TURN_USERNAME ?? "").trim();
    const credential = String(env.ICE_TURN_CREDENTIAL ?? "").trim();
    if (username) {
      turnServer.username = username;
    }
    if (credential) {
      turnServer.credential = credential;
    }
    iceServers.push(turnServer);
  }

  const rawTtlMinutes = Number.parseInt(String(env.ROOM_TTL_MINUTES ?? "10"), 10);
  const roomTtlMs =
    Number.isFinite(rawTtlMinutes) && rawTtlMinutes > 0 ? rawTtlMinutes * 60 * 1000 : 10 * 60 * 1000;

  return {
    host: listen.host,
    port: listen.port,
    iceServers,
    roomTtlMs,
    webDistDir: resolveWebDistDir(String(env.WEB_DIST_DIR ?? "").trim()),
    tlsCertFile: String(env.TLS_CERT_FILE ?? "").trim(),
    tlsKeyFile: String(env.TLS_KEY_FILE ?? "").trim(),
    version: String(env.SIGNAL_VERSION ?? SERVER_VERSION).trim() || "web-node"
  };
}

function encodeWsFrame(opcode, payloadBuffer) {
  const payload = Buffer.isBuffer(payloadBuffer) ? payloadBuffer : Buffer.from(payloadBuffer);
  const length = payload.length;
  let header;

  if (length < 126) {
    header = Buffer.from([0x80 | opcode, length]);
  } else if (length <= 0xffff) {
    header = Buffer.alloc(4);
    header[0] = 0x80 | opcode;
    header[1] = 126;
    header.writeUInt16BE(length, 2);
  } else {
    header = Buffer.alloc(10);
    header[0] = 0x80 | opcode;
    header[1] = 127;
    header.writeBigUInt64BE(BigInt(length), 2);
  }

  return Buffer.concat([header, payload]);
}

class WsClientConnection {
  constructor(socket, clientId, { onMessage, onClose, onError }) {
    this.socket = socket;
    this.id = clientId;
    this.roomId = "";
    this.closed = false;
    this.buffer = Buffer.alloc(0);
    this.fragmentChunks = null;
    this.onMessage = onMessage;
    this.onClose = onClose;
    this.onError = onError;

    socket.on("data", (chunk) => this.handleData(chunk));
    socket.on("close", () => this.markClosed());
    socket.on("end", () => this.markClosed());
    socket.on("error", (error) => {
      this.onError?.(error);
      this.markClosed();
    });
  }

  send(envelope) {
    if (this.closed || this.socket.destroyed) {
      return false;
    }

    const payload = Buffer.from(JSON.stringify(envelope), "utf8");
    this.socket.write(encodeWsFrame(0x1, payload));
    return true;
  }

  sendError(code, message) {
    return this.send(
      createEnvelope(MESSAGE_TYPES.ERROR, {
        code,
        message
      })
    );
  }

  close() {
    if (this.closed) {
      return;
    }

    try {
      if (!this.socket.destroyed) {
        this.socket.write(encodeWsFrame(0x8, Buffer.alloc(0)));
        this.socket.end();
      }
    } catch {
      // Ignore close write errors
    }

    this.markClosed();
  }

  markClosed() {
    if (this.closed) {
      return;
    }

    this.closed = true;
    this.buffer = Buffer.alloc(0);
    this.fragmentChunks = null;
    this.onClose?.(this);
  }

  handleData(chunk) {
    if (this.closed || !chunk?.length) {
      return;
    }

    this.buffer = this.buffer.length > 0 ? Buffer.concat([this.buffer, chunk]) : Buffer.from(chunk);

    while (this.buffer.length >= 2) {
      const firstByte = this.buffer[0];
      const secondByte = this.buffer[1];
      const fin = (firstByte & 0x80) !== 0;
      const opcode = firstByte & 0x0f;
      const masked = (secondByte & 0x80) !== 0;

      if (!masked) {
        this.close();
        return;
      }

      let offset = 2;
      let payloadLength = secondByte & 0x7f;

      if (payloadLength === 126) {
        if (this.buffer.length < 4) {
          return;
        }
        payloadLength = this.buffer.readUInt16BE(2);
        offset = 4;
      } else if (payloadLength === 127) {
        if (this.buffer.length < 10) {
          return;
        }
        const bigLength = this.buffer.readBigUInt64BE(2);
        if (bigLength > BigInt(MAX_WS_PAYLOAD_BYTES)) {
          this.close();
          return;
        }
        payloadLength = Number(bigLength);
        offset = 10;
      }

      if (payloadLength > MAX_WS_PAYLOAD_BYTES) {
        this.close();
        return;
      }

      const frameSize = offset + 4 + payloadLength;
      if (this.buffer.length < frameSize) {
        return;
      }

      const mask = this.buffer.subarray(offset, offset + 4);
      const payload = Buffer.alloc(payloadLength);
      for (let index = 0; index < payloadLength; index += 1) {
        payload[index] = this.buffer[offset + 4 + index] ^ mask[index & 3];
      }

      this.buffer = this.buffer.subarray(frameSize);
      this.handleFrame(opcode, fin, payload);
    }
  }

  handleFrame(opcode, fin, payload) {
    if (opcode === 0x8) {
      this.close();
      return;
    }

    if (opcode === 0x9) {
      if (!this.closed && !this.socket.destroyed) {
        this.socket.write(encodeWsFrame(0xA, payload));
      }
      return;
    }

    if (opcode === 0xA) {
      return;
    }

    if (opcode === 0x1) {
      if (!fin) {
        this.fragmentChunks = [payload];
        return;
      }

      this.dispatchTextPayload(payload);
      return;
    }

    if (opcode === 0x0 && this.fragmentChunks) {
      this.fragmentChunks.push(payload);
      const totalSize = this.fragmentChunks.reduce((sum, item) => sum + item.length, 0);
      if (totalSize > MAX_WS_PAYLOAD_BYTES) {
        this.close();
        return;
      }

      if (fin) {
        const merged = Buffer.concat(this.fragmentChunks);
        this.fragmentChunks = null;
        this.dispatchTextPayload(merged);
      }
      return;
    }

    this.close();
  }

  dispatchTextPayload(payloadBuffer) {
    try {
      const parsed = JSON.parse(payloadBuffer.toString("utf8"));
      const envelope = assertEnvelope(parsed);
      this.onMessage?.(this, envelope);
    } catch (error) {
      this.sendError("bad_request", error.message || "invalid signaling message");
    }
  }
}

class SignalingHub {
  constructor({ iceServers, roomTtlMs }) {
    this.iceServers = iceServers;
    this.roomTtlMs = roomTtlMs;
    this.rooms = new Map();
  }

  createRoom(client) {
    if (client.roomId) {
      return {
        error: {
          code: "client_already_in_room",
          message: `client is already in a room: ${client.roomId}`
        }
      };
    }

    for (let attempt = 0; attempt < 20; attempt += 1) {
      const roomId = String(crypto.randomInt(0, 1_000_000)).padStart(6, "0");
      if (this.rooms.has(roomId)) {
        continue;
      }

      const now = Date.now();
      const expiresAt = now + this.roomTtlMs;
      client.roomId = roomId;
      this.rooms.set(roomId, {
        id: roomId,
        host: client,
        guest: null,
        createdAt: now,
        expiresAt
      });

      return {
        roomId,
        expiresAt
      };
    }

    return {
      error: {
        code: "bad_request",
        message: "unable to allocate room id"
      }
    };
  }

  joinRoom(rawRoomId, client) {
    if (client.roomId) {
      return {
        error: {
          code: "client_already_in_room",
          message: `client is already in a room: ${client.roomId}`
        }
      };
    }

    const roomId = normalizeRoomCode(rawRoomId);
    if (!isValidRoomCode(roomId)) {
      return {
        error: {
          code: "bad_request",
          message: "roomId must be a 6 digit code"
        }
      };
    }

    const room = this.rooms.get(roomId);
    if (!room) {
      return {
        error: {
          code: "room_not_found",
          message: `room does not exist: ${roomId}`
        }
      };
    }

    if (this.isRoomExpired(room)) {
      this.closeRoom(room);
      return {
        error: {
          code: "room_expired",
          message: `room has expired: ${roomId}`
        }
      };
    }

    if (room.guest) {
      return {
        error: {
          code: "room_full",
          message: `room is full: ${roomId}`
        }
      };
    }

    client.roomId = roomId;
    room.guest = client;

    return {
      roomId,
      host: room.host,
      expiresAt: room.expiresAt
    };
  }

  relayToPeer(sender, envelope) {
    const room = sender.roomId ? this.rooms.get(sender.roomId) : null;
    if (!room) {
      return {
        error: {
          code: "peer_not_connected",
          message: "peer is not connected"
        }
      };
    }

    if (this.isRoomExpired(room)) {
      this.closeRoom(room);
      return {
        error: {
          code: "room_expired",
          message: `room has expired: ${room.id}`
        }
      };
    }

    const peer = room.host === sender ? room.guest : room.guest === sender ? room.host : null;
    if (!peer) {
      return {
        error: {
          code: "peer_not_connected",
          message: "peer is not connected"
        }
      };
    }

    peer.send(envelope);
    return {};
  }

  remove(client) {
    if (!client.roomId) {
      return null;
    }

    const room = this.rooms.get(client.roomId);
    if (!room) {
      client.roomId = "";
      return null;
    }

    const peer = room.host === client ? room.guest : room.guest === client ? room.host : null;
    const roomId = room.id;
    this.closeRoom(room);

    return {
      peer,
      roomId,
      roomClosed: true
    };
  }

  expireIdleRooms(now = Date.now()) {
    const expired = [];

    for (const room of this.rooms.values()) {
      if (room.guest || !this.isRoomExpired(room, now)) {
        continue;
      }

      if (room.host) {
        expired.push({
          host: room.host,
          roomId: room.id
        });
      }

      this.closeRoom(room);
    }

    return expired;
  }

  isRoomExpired(room, now = Date.now()) {
    return Boolean(room?.expiresAt && room.expiresAt <= now);
  }

  closeRoom(room) {
    if (!room) {
      return;
    }

    if (room.host) {
      room.host.roomId = "";
    }
    if (room.guest) {
      room.guest.roomId = "";
    }
    this.rooms.delete(room.id);
  }
}

function writeJson(res, statusCode, payload) {
  const body = JSON.stringify(payload);
  res.writeHead(statusCode, {
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body)
  });
  res.end(body);
}

function applyCorsHeaders(res) {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type, X-Client-Id");
  res.setHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
}

function serveStaticFile(req, res, filePath, cacheControl) {
  const ext = path.extname(filePath).toLowerCase();
  const contentType = MIME_TYPES[ext] || "application/octet-stream";

  fs.stat(filePath, (statError, stat) => {
    if (statError || !stat.isFile()) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }

    res.writeHead(200, {
      "Content-Type": contentType,
      "Content-Length": stat.size,
      "Cache-Control": cacheControl
    });

    if (req.method === "HEAD") {
      res.end();
      return;
    }

    fs.createReadStream(filePath).pipe(res);
  });
}

function serveWebRequest(req, res, pathname, webDistDir) {
  if (req.method !== "GET" && req.method !== "HEAD") {
    res.writeHead(405, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Method Not Allowed");
    return;
  }

  if (!webDistDir) {
    if (pathname !== "/") {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }

    const html = `<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>墨盒轻传 网页直传服务</title></head><body style="font-family:sans-serif;padding:32px;line-height:1.6;"><h1>墨盒轻传 信令服务运行中</h1><p>未检测到前端构建目录。请先运行 <code>pnpm build:web</code>，再启动 <code>pnpm start:web</code> 即可通过网页访问传输。</p></body></html>`;
    res.writeHead(200, {
      "Content-Type": "text/html; charset=utf-8",
      "Content-Length": Buffer.byteLength(html)
    });
    res.end(req.method === "HEAD" ? undefined : html);
    return;
  }

  const cleanRoot = path.resolve(webDistDir);
  const rootPrefix = cleanRoot.endsWith(path.sep) ? cleanRoot : `${cleanRoot}${path.sep}`;
  const indexPath = path.join(cleanRoot, "index.html");
  let decodedPath;

  try {
    decodedPath = decodeURIComponent(pathname);
  } catch {
    res.writeHead(400, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Bad Request");
    return;
  }

  const normalizedUrlPath = path.posix.normalize(`/${decodedPath}`);
  const relPath = normalizedUrlPath.replace(/^\/+/, "");

  if (relPath) {
    const targetPath = path.resolve(cleanRoot, relPath);
    if (targetPath.startsWith(rootPrefix)) {
      try {
        if (fs.statSync(targetPath).isFile()) {
          const cacheControl = normalizedUrlPath.startsWith("/assets/")
            ? "public, max-age=31536000, immutable"
            : "no-cache";
          serveStaticFile(req, res, targetPath, cacheControl);
          return;
        }
      } catch {
        // Fall through to 404 or SPA index
      }
    }

    if (normalizedUrlPath.startsWith("/assets/") || path.extname(relPath)) {
      res.writeHead(404, { "Content-Type": "text/plain; charset=utf-8" });
      res.end("Not Found");
      return;
    }
  }

  serveStaticFile(req, res, indexPath, "no-cache");
}

export function createWebTransferServer(options = {}) {
  const baseConfig = loadServerConfig(process.env);
  const config = {
    ...baseConfig,
    ...options
  };
  const logger = options.logger ?? console;
  const hub = new SignalingHub({
    iceServers: config.iceServers,
    roomTtlMs: config.roomTtlMs
  });
  const activeClients = new Set();

  const requestListener = (req, res) => {
    applyCorsHeaders(res);

    if (req.method === "OPTIONS") {
      res.writeHead(204);
      res.end();
      return;
    }

    const requestUrl = new URL(req.url || "/", "http://localhost");
    const pathname = requestUrl.pathname;

    if (pathname === "/health") {
      writeJson(res, 200, { status: "ok" });
      return;
    }

    if (pathname === "/version") {
      writeJson(res, 200, { version: config.version });
      return;
    }

    if (pathname === "/ice-config") {
      writeJson(res, 200, { iceServers: config.iceServers });
      return;
    }

    serveWebRequest(req, res, pathname, config.webDistDir);
  };

  const useTls = Boolean(config.tlsCertFile && config.tlsKeyFile);
  const httpServer = useTls
    ? https.createServer(
        {
          cert: fs.readFileSync(config.tlsCertFile),
          key: fs.readFileSync(config.tlsKeyFile)
        },
        requestListener
      )
    : http.createServer(requestListener);

  const handleClientMessage = (client, incoming) => {
    const payload = incoming.payload ?? {};

    switch (incoming.type) {
      case MESSAGE_TYPES.PING:
        client.send(createEnvelope(MESSAGE_TYPES.PONG, { status: "ok" }));
        return;

      case MESSAGE_TYPES.CREATE_ROOM: {
        const result = hub.createRoom(client);
        if (result.error) {
          client.sendError(result.error.code, result.error.message);
          return;
        }

        client.send(
          createEnvelope(MESSAGE_TYPES.ROOM_CREATED, {
            roomId: result.roomId,
            clientId: client.id,
            iceServers: config.iceServers,
            expiresAt: result.expiresAt
          })
        );
        return;
      }

      case MESSAGE_TYPES.JOIN_ROOM: {
        const result = hub.joinRoom(payload.roomId, client);
        if (result.error) {
          client.sendError(result.error.code, result.error.message);
          return;
        }

        client.send(
          createEnvelope(MESSAGE_TYPES.ROOM_JOINED, {
            roomId: result.roomId,
            clientId: client.id,
            iceServers: config.iceServers,
            expiresAt: result.expiresAt
          })
        );

        result.host.send(
          createEnvelope(MESSAGE_TYPES.PEER_JOINED, {
            roomId: result.roomId,
            peerClientId: client.id
          })
        );
        return;
      }

      case MESSAGE_TYPES.OFFER:
      case MESSAGE_TYPES.ANSWER:
      case MESSAGE_TYPES.ICE_CANDIDATE: {
        const result = hub.relayToPeer(client, createEnvelope(incoming.type, payload));
        if (result.error) {
          client.sendError(result.error.code, result.error.message);
        }
        return;
      }

      default:
        client.sendError("unsupported_message", "unsupported message type");
    }
  };

  httpServer.on("upgrade", (req, socket, head) => {
    const requestUrl = new URL(req.url || "/", "http://localhost");
    if (requestUrl.pathname !== "/ws") {
      socket.write("HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n");
      socket.destroy();
      return;
    }

    const upgradeHeader = String(req.headers.upgrade ?? "").toLowerCase();
    const versionHeader = String(req.headers["sec-websocket-version"] ?? "").trim();
    const keyHeader = String(req.headers["sec-websocket-key"] ?? "").trim();

    if (upgradeHeader !== "websocket" || versionHeader !== "13" || !keyHeader) {
      socket.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n");
      socket.destroy();
      return;
    }

    const acceptKey = crypto
      .createHash("sha1")
      .update(keyHeader + WEBSOCKET_GUID)
      .digest("base64");

    socket.write(
      [
        "HTTP/1.1 101 Switching Protocols",
        "Upgrade: websocket",
        "Connection: Upgrade",
        `Sec-WebSocket-Accept: ${acceptKey}`,
        "",
        ""
      ].join("\r\n")
    );

    const clientIdHeader = String(req.headers["x-client-id"] ?? "").trim();
    const clientId = clientIdHeader || crypto.randomBytes(8).toString("hex");
    const client = new WsClientConnection(socket, clientId, {
      onMessage: handleClientMessage,
      onClose: (closedClient) => {
        activeClients.delete(closedClient);
        const removed = hub.remove(closedClient);
        if (removed?.peer) {
          removed.peer.send(
            createEnvelope(MESSAGE_TYPES.PEER_LEFT, {
              roomId: removed.roomId,
              clientId: closedClient.id,
              roomClosed: removed.roomClosed
            })
          );
        }
      },
      onError: (error) => {
        if (error?.code !== "ECONNRESET") {
          logger?.error?.(`[web-server] websocket error (${clientId}):`, error.message);
        }
      }
    });

    activeClients.add(client);
    if (head?.length) {
      client.handleData(head);
    }
  });

  const expiryIntervalMs = Number(options.expirySweepIntervalMs) || 5000;
  const expiryTimer = setInterval(() => {
    for (const expired of hub.expireIdleRooms(Date.now())) {
      expired.host.sendError("room_expired", "room expired before another device joined");
    }
  }, expiryIntervalMs);
  expiryTimer.unref();

  return {
    config,
    httpServer,
    async start() {
      await new Promise((resolve, reject) => {
        httpServer.once("error", reject);
        httpServer.listen(config.port, config.host, () => {
          httpServer.off("error", reject);
          resolve();
        });
      });

      const address = httpServer.address();
      const port = typeof address === "object" && address ? address.port : config.port;
      const protocol = useTls ? "https" : "http";
      const displayHost = config.host === "0.0.0.0" ? "127.0.0.1" : config.host;

      return {
        host: config.host,
        port,
        protocol,
        url: `${protocol}://${displayHost}:${port}`,
        wsUrl: `${useTls ? "wss" : "ws"}://${displayHost}:${port}/ws`
      };
    },
    async close() {
      clearInterval(expiryTimer);
      for (const client of [...activeClients]) {
        client.close();
        client.socket.destroy();
      }
      activeClients.clear();
      await new Promise((resolve) => {
        httpServer.close(() => resolve());
      });
    }
  };
}

const isDirectExecution = process.argv[1] && path.resolve(process.argv[1]) === __filename;

if (isDirectExecution) {
  const server = createWebTransferServer();
  const info = await server.start();
  console.log(`[web-server] listening on ${info.url} (${info.host}:${info.port})`);
  console.log(`[web-server] signaling endpoint: ${info.wsUrl}`);
  if (server.config.webDistDir) {
    console.log(`[web-server] serving web UI from ${server.config.webDistDir}`);
  } else {
    console.log("[web-server] web UI directory not found; run `pnpm build:web` first");
  }

  const shutdown = async () => {
    await server.close();
    process.exit(0);
  };
  process.on("SIGINT", shutdown);
  process.on("SIGTERM", shutdown);
}
