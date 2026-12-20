import { access, mkdir, readFile, readdir, stat, writeFile } from "node:fs/promises";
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
const APP_DISPLAY_NAME = "墨盒轻传";

const peerId = generateClientId();
const discoveryService = new LanDiscoveryService({ peerId });
const lanSignalServer = new LanSignalServer();

let mainWindow = null;
let lanReceiverState = null;
let lanReceiverDeviceName = APP_DISPLAY_NAME;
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

function normalizeSharedRelativePath(relativePath) {
  return String(relativePath || "")
    .trim()
    .replace(/\\/g, "/")
    .replace(/^\.\/+/, "")
    .split("/")
    .map((segment) => segment.trim())
    .filter((segment) => segment && segment !== "." && segment !== "..")
    .join("/");
}

function normalizePathForComparison(value) {
  return process.platform === "win32" ? value.toLowerCase() : value;
}

function resolveSharedTargetPath(rootPath, relativePath = "") {
  const normalizedRootPath = String(rootPath || "").trim();
  if (!normalizedRootPath) {
    throw new Error("rootPath is required");
  }

  const resolvedRootPath = path.resolve(normalizedRootPath);
  const normalizedRelativePath = normalizeSharedRelativePath(relativePath);
  const resolvedTargetPath = normalizedRelativePath
    ? path.resolve(resolvedRootPath, ...normalizedRelativePath.split("/"))
    : resolvedRootPath;
  const comparableRootPath = normalizePathForComparison(resolvedRootPath);
  const comparableTargetPath = normalizePathForComparison(resolvedTargetPath);
  const rootPrefix = comparableRootPath.endsWith(path.sep) ? comparableRootPath : `${comparableRootPath}${path.sep}`;

  if (comparableTargetPath !== comparableRootPath && !comparableTargetPath.startsWith(rootPrefix)) {
    throw new Error("shared path escapes selected root");
  }

  return {
    resolvedRootPath,
    normalizedRelativePath,
    resolvedTargetPath
  };
}

function resolveMimeType(filePath) {
  const extension = path.extname(filePath).toLowerCase();
  switch (extension) {
    case ".mp4":
      return "video/mp4";
    case ".mkv":
      return "video/x-matroska";
    case ".mov":
      return "video/quicktime";
    case ".avi":
      return "video/x-msvideo";
    case ".mp3":
      return "audio/mpeg";
    case ".wav":
      return "audio/wav";
    case ".flac":
      return "audio/flac";
    case ".jpg":
    case ".jpeg":
      return "image/jpeg";
    case ".png":
      return "image/png";
    case ".gif":
      return "image/gif";
    case ".webp":
      return "image/webp";
    case ".pdf":
      return "application/pdf";
    case ".txt":
      return "text/plain";
    case ".md":
      return "text/markdown";
    case ".json":
      return "application/json";
    case ".zip":
      return "application/zip";
    default:
      return "application/octet-stream";
  }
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

async function listSharedDirectory(rootPath, directoryPath = "") {
  const { resolvedRootPath, normalizedRelativePath, resolvedTargetPath } = resolveSharedTargetPath(
    rootPath,
    directoryPath
  );
  const rootStat = await stat(resolvedRootPath);
  if (!rootStat.isDirectory()) {
    throw new Error("shared root is not a directory");
  }

  const targetStat = await stat(resolvedTargetPath);
  if (!targetStat.isDirectory()) {
    throw new Error("requested shared path is not a directory");
  }

  const entries = await readdir(resolvedTargetPath, {
    withFileTypes: true
  });
  const normalizedEntries = [];

  for (const entry of entries) {
    const entryPath = path.join(resolvedTargetPath, entry.name);
    let entryStat;

    try {
      entryStat = await stat(entryPath);
    } catch {
      continue;
    }

    const entryType = entryStat.isDirectory() ? "directory" : entryStat.isFile() ? "file" : "";
    if (!entryType) {
      continue;
    }

    const relativeEntryPath = normalizedRelativePath
      ? `${normalizedRelativePath}/${entry.name}`
      : entry.name;

    normalizedEntries.push({
      name: entry.name,
      relativePath: relativeEntryPath,
      entryType,
      size: entryType === "file" ? entryStat.size : 0,
      mimeType: entryType === "file" ? resolveMimeType(entryPath) : "",
      modifiedAt: Math.floor(entryStat.mtimeMs)
    });
  }

  normalizedEntries.sort((left, right) => {
    if (left.entryType !== right.entryType) {
      return left.entryType === "directory" ? -1 : 1;
    }

    return left.name.localeCompare(right.name, undefined, {
      numeric: true,
      sensitivity: "base"
    });
  });

  return {
    rootPath: resolvedRootPath,
    shareName: path.basename(resolvedRootPath) || resolvedRootPath,
    directoryPath: normalizedRelativePath,
    entries: normalizedEntries
  };
}

async function resolveSharedFileDescriptor(rootPath, relativePath = "") {
  const { resolvedRootPath, normalizedRelativePath, resolvedTargetPath } = resolveSharedTargetPath(
    rootPath,
    relativePath
  );
  const fileStat = await stat(resolvedTargetPath);
  if (!fileStat.isFile()) {
    throw new Error("requested shared path is not a file");
  }

  return {
    rootPath: resolvedRootPath,
    filePath: resolvedTargetPath,
    name: path.basename(resolvedTargetPath),
    relativePath: normalizedRelativePath || path.basename(resolvedTargetPath),
    size: fileStat.size,
    mimeType: resolveMimeType(resolvedTargetPath),
    modifiedAt: Math.floor(fileStat.mtimeMs)
  };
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
    title: APP_DISPLAY_NAME,
    width: 1400,
    height: 900,
    minWidth: 1100,
    minHeight: 760,
    backgroundColor: "#f4ede4",
    icon: path.join(__dirname, "..", app.isPackaged ? "dist" : "public", "logo-mohe-bear.png"),
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false
    }
  });

  // The shared HTML title describes the web client only.
  window.on("page-title-updated", (event) => event.preventDefault());
  const rendererUrl = !app.isPackaged && process.env.ELECTRON_RENDERER_URL;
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
    appName: APP_DISPLAY_NAME,
    peerId,
    defaultSignalUrl: normalizeSignalUrl(
      process.env.VITE_DEFAULT_SIGNAL_URL ?? "ws://127.0.0.1:8080/ws"
    ),
    defaultStunUrls: DEFAULT_STUN_URLS
  }));

  ipcMain.handle("lan:start-receiver", async (_event, payload = {}) => {
    lanReceiverDeviceName = payload.deviceName || APP_DISPLAY_NAME;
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
  ipcMain.handle("file:pick-shared-directory", async () => {
    const targetWindow = mainWindow && !mainWindow.isDestroyed() ? mainWindow : undefined;
    const result = await dialog.showOpenDialog(targetWindow, {
      title: "选择要共享给已连接设备的目录",
      defaultPath: app.getPath("documents"),
      properties: ["openDirectory"]
    });

    if (result.canceled || result.filePaths.length === 0) {
      return {
        canceled: true
      };
    }

    return {
      canceled: false,
      directoryPath: result.filePaths[0],
      shareName: path.basename(result.filePaths[0]) || result.filePaths[0]
    };
  });
  ipcMain.handle("file:list-shared-directory", async (_event, payload = {}) =>
    listSharedDirectory(payload.rootPath, payload.directoryPath)
  );
  ipcMain.handle("file:resolve-shared-file", async (_event, payload = {}) =>
    resolveSharedFileDescriptor(payload.rootPath, payload.relativePath)
  );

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
