import { access, mkdir, readFile, stat, writeFile } from "node:fs/promises";
import { constants as fsConstants } from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

import electron from "electron";

import {
  DEFAULT_STUN_URLS,
  createLanPairingSession,
  generateClientId,
  normalizeSignalUrl
} from "@p2p/shared-protocol";

import { LanDiscoveryService } from "./services/lanDiscoveryService.mjs";
import { LanSignalServer } from "./services/lanSignalServer.mjs";

const { app, BrowserWindow, dialog, ipcMain, session: electronSession } = electron;

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const peerId = generateClientId();
const discoveryService = new LanDiscoveryService({ peerId });
const lanSignalServer = new LanSignalServer();

let mainWindow = null;
let lanReceiverState = null;
let lanReceiverDeviceName = app.getName();
let lanReceiverRefreshTimer = null;

function sanitizeFileName(fileName) {
  const normalized = String(fileName || "received-file").trim();
  const sanitized = normalized.replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_");
  return sanitized || "received-file";
}

function sanitizePathSegment(segment) {
  const normalized = String(segment || "").trim();
  if (!normalized || normalized === "." || normalized === "..") {
    return "";
  }

  return normalized.replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_");
}

function sanitizeRelativeFilePath(relativePath, fallbackName) {
  const segments = String(relativePath || "")
    .trim()
    .replace(/\\/g, "/")
    .replace(/^\.\/+/, "")
    .split("/")
    .map(sanitizePathSegment)
    .filter(Boolean);

  if (segments.length === 0) {
    return sanitizeFileName(fallbackName);
  }

  const fileName = sanitizeFileName(segments.pop() || fallbackName);
  return path.join(...segments, fileName);
}

async function pathExists(filePath) {
  try {
    await access(filePath, fsConstants.F_OK);
    return true;
  } catch {
    return false;
  }
}

async function ensureUniqueFilePath(filePath) {
  const ext = path.extname(filePath);
  const baseName = path.basename(filePath, ext);
  const directoryPath = path.dirname(filePath);
  let candidatePath = filePath;
  let suffix = 1;

  while (await pathExists(candidatePath)) {
    candidatePath = path.join(directoryPath, `${baseName} (${suffix})${ext}`);
    suffix += 1;
  }

  return candidatePath;
}

async function writeReceivedFileToPath(filePath, binaryPayload) {
  await mkdir(path.dirname(filePath), {
    recursive: true
  });
  await writeFile(filePath, toBuffer(binaryPayload));
  return filePath;
}

async function writeReceivedFileToDirectory(directoryPath, payload = {}) {
  const fileName = sanitizeFileName(payload.name);
  const relativePath = sanitizeRelativeFilePath(payload.relativePath, fileName);
  const requestedPath = path.join(directoryPath, relativePath);
  const uniquePath = await ensureUniqueFilePath(requestedPath);
  await writeReceivedFileToPath(uniquePath, payload.buffer);
  return uniquePath;
}

function toBuffer(binaryPayload) {
  if (binaryPayload instanceof ArrayBuffer) {
    return Buffer.from(binaryPayload);
  }

  if (ArrayBuffer.isView(binaryPayload)) {
    return Buffer.from(binaryPayload.buffer, binaryPayload.byteOffset, binaryPayload.byteLength);
  }

  throw new Error("invalid file buffer payload");
}

function toArrayBuffer(binaryPayload) {
  const buffer = toBuffer(binaryPayload);
  return buffer.buffer.slice(buffer.byteOffset, buffer.byteOffset + buffer.byteLength);
}

function createWindow() {
  const window = new BrowserWindow({
    width: 1400,
    height: 900,
    minWidth: 1100,
    minHeight: 760,
    backgroundColor: "#f4ede4",
    webPreferences: {
      preload: path.join(__dirname, "preload.mjs"),
      contextIsolation: true,
      nodeIntegration: false
    }
  });

  const rendererUrl = process.env.ELECTRON_RENDERER_URL;
  if (rendererUrl) {
    void window.loadURL(rendererUrl);
  } else {
    void window.loadFile(path.join(__dirname, "..", "dist", "index.html"));
  }

  return window;
}

function allowsVideoCapture(permission, details = {}) {
  if (permission !== "media") {
    return false;
  }

  const mediaTypes = Array.isArray(details.mediaTypes) ? details.mediaTypes : [];
  return mediaTypes.includes("video") && !mediaTypes.includes("audio");
}

function configureDesktopMediaPermissions() {
  const defaultSession = electronSession.defaultSession;
  if (!defaultSession) {
    return;
  }

  defaultSession.setPermissionCheckHandler((_webContents, permission, _origin, details) =>
    allowsVideoCapture(permission, details)
  );
  defaultSession.setPermissionRequestHandler((webContents, permission, callback, details) => {
    const fromMainWindow = Boolean(
      mainWindow && !mainWindow.isDestroyed() && webContents.id === mainWindow.webContents.id
    );
    callback(fromMainWindow && allowsVideoCapture(permission, details));
  });
}

function pushPeers(peers) {
  if (!mainWindow || mainWindow.isDestroyed()) {
    return;
  }

  mainWindow.webContents.send("lan:peers", peers);
}

function createInactiveLanReceiverState() {
  return {
    active: false,
    signalPort: null,
    pairingCode: "----",
    expiresAt: 0
  };
}

function cloneLanReceiverState() {
  return lanReceiverState
    ? {
        ...lanReceiverState
      }
    : createInactiveLanReceiverState();
}

function pushLanReceiverState() {
  if (!mainWindow || mainWindow.isDestroyed()) {
    return;
  }

  mainWindow.webContents.send("lan:receiver-state", cloneLanReceiverState());
}

function clearLanReceiverRefreshTimer() {
  if (lanReceiverRefreshTimer) {
    clearTimeout(lanReceiverRefreshTimer);
    lanReceiverRefreshTimer = null;
  }
}

function scheduleLanReceiverRefresh() {
  clearLanReceiverRefreshTimer();

  if (!lanReceiverState?.active || !lanReceiverState.expiresAt) {
    return;
  }

  const delayMs = Math.max(1000, lanReceiverState.expiresAt - Date.now());
  lanReceiverRefreshTimer = setTimeout(() => {
    void refreshLanReceiverSession("expired").catch((error) => {
      console.error("[lan-receiver-refresh]", error);
    });
  }, delayMs);
}

async function applyLanReceiverSession(session) {
  if (!lanSignalServer.port) {
    throw new Error("LAN signaling server is not running");
  }

  lanSignalServer.setReceiverSession(session);
  lanReceiverState = {
    active: true,
    signalPort: lanSignalServer.port,
    pairingCode: session.pairingCode,
    expiresAt: session.expiresAt
  };
  scheduleLanReceiverRefresh();

  await discoveryService.start({
    deviceName: lanReceiverDeviceName,
    signalPort: lanSignalServer.port,
    pairingToken: session.pairingToken,
    pairingCode: session.pairingCode,
    expiresAt: session.expiresAt
  });

  pushPeers(discoveryService.listPeers());
  pushLanReceiverState();
  return cloneLanReceiverState();
}

async function refreshLanReceiverSession(reason = "manual") {
  if (!lanSignalServer.port) {
    return cloneLanReceiverState();
  }

  const session = createLanPairingSession();
  const nextState = await applyLanReceiverSession(session);

  if (reason === "accepted") {
    console.info("[lan-receiver] pairing session rotated after accepting a nearby-device request");
  }

  return nextState;
}

function resetLanReceiverState() {
  clearLanReceiverRefreshTimer();
  lanSignalServer.setReceiverSession(null);
  lanReceiverState = createInactiveLanReceiverState();
  pushLanReceiverState();
}

async function bootstrap() {
  configureDesktopMediaPermissions();
  mainWindow = createWindow();

  discoveryService.on("peers-updated", (peers) => {
    pushPeers(peers);
  });

  discoveryService.on("error", (error) => {
    console.error("[lan-discovery]", error);
  });

  lanSignalServer.on("signal-request", (request) => {
    if (!mainWindow || mainWindow.isDestroyed()) {
      return;
    }

    void refreshLanReceiverSession("accepted").catch((error) => {
      console.error("[lan-receiver-rotate]", error);
    });
    mainWindow.webContents.send("lan:signal-request", request);
  });

  ipcMain.handle("app:get-config", () => ({
    appName: app.getName(),
    peerId,
    defaultSignalUrl: normalizeSignalUrl(
      process.env.VITE_DEFAULT_SIGNAL_URL ?? "ws://127.0.0.1:8080/ws"
    ),
    defaultStunUrls: DEFAULT_STUN_URLS
  }));

  ipcMain.handle("lan:start-receiver", async (_event, payload = {}) => {
    lanReceiverDeviceName = payload.deviceName || app.getName();
    await lanSignalServer.start();
    const receiverState = await refreshLanReceiverSession("manual");

    return {
      peerId,
      ...receiverState
    };
  });

  ipcMain.handle("lan:stop-receiver", async () => {
    resetLanReceiverState();
    await discoveryService.stop();
    await lanSignalServer.stop();
    return true;
  });

  ipcMain.handle("lan:get-receiver-state", () => cloneLanReceiverState());
  ipcMain.handle("lan:list-peers", () => discoveryService.listPeers());
  ipcMain.handle("lan:respond-signal", async (_event, payload) =>
    lanSignalServer.respond(payload.requestId, payload.response)
  );
  ipcMain.handle("file:save-received", async (_event, payload = {}) => {
    const fileName = sanitizeFileName(payload.name);
    const defaultRelativePath = sanitizeRelativeFilePath(payload.relativePath, fileName);
    const targetWindow = mainWindow && !mainWindow.isDestroyed() ? mainWindow : undefined;
    const { canceled, filePath } = await dialog.showSaveDialog(targetWindow, {
      title: "保存接收文件",
      defaultPath: path.join(app.getPath("downloads"), defaultRelativePath)
    });

    if (canceled || !filePath) {
      return {
        canceled: true
      };
    }

    await writeReceivedFileToPath(filePath, payload.buffer);
    return {
      canceled: false,
      filePath
    };
  });
  ipcMain.handle("file:restore-queued-source", async (_event, payload = {}) => {
    const filePath = String(payload.filePath ?? "").trim();
    if (!filePath) {
      throw new Error("filePath is required");
    }

    const fileStat = await stat(filePath);
    if (!fileStat.isFile()) {
      throw new Error("source path is not a file");
    }

    const buffer = await readFile(filePath);
    return {
      size: fileStat.size,
      lastModified: fileStat.mtimeMs,
      buffer: toArrayBuffer(buffer)
    };
  });
  ipcMain.handle("file:pick-received-directory", async (_event, payload = {}) => {
    const targetWindow = mainWindow && !mainWindow.isDestroyed() ? mainWindow : undefined;
    const suggestedName = sanitizePathSegment(payload.suggestedName || "p2p-received") || "p2p-received";
    const result = await dialog.showOpenDialog(targetWindow, {
      title: "选择接收文件导出目录",
      defaultPath: path.join(app.getPath("downloads"), suggestedName),
      properties: ["openDirectory", "createDirectory"]
    });

    if (result.canceled || result.filePaths.length === 0) {
      return {
        canceled: true
      };
    }

    return {
      canceled: false,
      directoryPath: result.filePaths[0]
    };
  });
  ipcMain.handle("file:save-received-to-directory", async (_event, payload = {}) => {
    if (!payload.directoryPath) {
      throw new Error("directoryPath is required");
    }

    const filePath = await writeReceivedFileToDirectory(payload.directoryPath, payload);
    return {
      filePath
    };
  });

  app.on("activate", () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      mainWindow = createWindow();
    }
  });
}

app.whenReady().then(bootstrap);

app.on("window-all-closed", async () => {
  resetLanReceiverState();
  await discoveryService.stop();
  await lanSignalServer.stop();

  if (process.platform !== "darwin") {
    app.quit();
  }
});
