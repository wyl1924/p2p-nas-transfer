<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from "vue";
import ElMessage from "element-plus/es/components/message/index.mjs";

import {
  LAN_SIGNAL_TIMEOUT_MS,
  createRoomInvitePayload,
  generateClientId,
  isValidRoomCode,
  normalizeRoomCode,
  normalizeSignalUrl,
  normalizeTransferRelativePath,
  parseRoomInvitePayload
} from "@p2p/shared-protocol";

import {
  TRANSFER_CONTROL_KINDS,
  buildTransferFingerprint,
  canResumeIncomingTransfer,
  createIncomingTransfer,
  createOutgoingTransfer,
  createPeerMessageHandler,
  createTransferHistoryEntry,
  digestArrayBuffer,
  estimateRemainingSeconds,
  formatBytes,
  formatDuration,
  formatSpeed,
  summarizeReceivedChunks
} from "./services/fileTransfer";
import { collectDroppedFiles } from "./services/dragDropFiles.js";
import {
  RECEIVED_FILE_CACHE_MAX_BYTES,
  canPersistReceivedFileLocally,
  deletePersistedReceivedFile,
  loadPersistedReceivedFile,
  persistReceivedFile,
  prunePersistedReceivedFiles
} from "./services/receivedFileStore.js";
import { SECURE_CHANNEL_ALGORITHM, SecureChannel } from "./services/secureChannel.js";
import {
  deletePersistedIncomingTransfer,
  loadPersistedIncomingTransfer,
  persistIncomingChunk,
  pruneStalePersistedTransfers,
  truncatePersistedIncomingTransfer
} from "./services/resumeStore.js";
import {
  loadPersistedOutgoingQueueEntries,
  persistOutgoingQueueEntries
} from "./services/outgoingQueueStore.js";
import {
  clearPersistedTransferHistoryEntries,
  loadPersistedTransferHistoryEntries,
  persistTransferHistoryEntries
} from "./services/transferHistoryStore.js";
import { analyzeConnectionAdvisor } from "./services/connectionAdvisor.js";
import { probeSignalServer } from "./services/signalProbe.js";
import { createQrCodeSvg } from "./services/qrCode.js";
import { detectQrCode, isQrCodeDetectionSupported, loadQrDetectableImage } from "./services/qrScanner.js";
import { SignalingClient } from "./services/signalingClient";
import { WebRTCSession } from "./services/webrtcSession";
import { canUseTransferCrypto } from "./services/transferCrypto.js";
import {
  buildWebRoomShareUrl,
  extractRoomJoinParamsFromLocation,
  resolveWebSignalUrl,
  tryCopyText
} from "./services/webRuntime.js";

const brandLogoUrl = `${import.meta.env.BASE_URL}logo-mohe-bear.png`;
const nativeDesktopApi = window.p2pDesktop ?? null;
const isWebMode = !nativeDesktopApi;
const transferCryptoAvailable = canUseTransferCrypto();
const isPlainHttp = isWebMode && window.location.protocol === "http:" && !window.isSecureContext;
const cameraAvailable = typeof navigator.mediaDevices?.getUserMedia === "function";
const cryptoUnavailableMessage = "当前浏览器不支持文件加密，请更换浏览器。";
const filePrivacyNotice = "信令服务器只转发连接信息，不会收到你的文件名、大小或内容。";
const desktopApi = nativeDesktopApi ?? {
  async getConfig() {
    return {
      appName: "墨盒轻传",
      peerId: generateClientId(),
      defaultSignalUrl: resolveWebSignalUrl({
        envSignalUrl: import.meta.env?.VITE_DEFAULT_SIGNAL_URL || ""
      }),
      defaultStunUrls: ["stun:stun.l.google.com:19302"]
    };
  },
  async startLanReceiver() {
    throw new Error("局域网接收器仅在 Electron 桌面客户端中可用");
  },
  async stopLanReceiver() {
    return true;
  },
  async getLanReceiverState() {
    return {
      active: false,
      signalPort: null,
      pairingCode: "----",
      expiresAt: 0
    };
  },
  async listLanPeers() {
    return [];
  },
  async respondToLanSignal() {
    return true;
  },
  async restoreQueuedSourceFile() {
    throw new Error("发送队列恢复仅在 Electron 桌面客户端中可用");
  },
  onLanPeers() {
    return () => {};
  },
  onLanSignalRequest() {
    return () => {};
  },
  onLanReceiverState() {
    return () => {};
  },
  async saveReceivedFile() {
    return {
      canceled: true
    };
  },
  async pickReceivedDirectory() {
    return {
      canceled: true
    };
  },
  async saveReceivedFileToDirectory() {
    return {
      filePath: ""
    };
  },
  async pickSharedDirectory() {
    return {
      canceled: true
    };
  },
  async listSharedDirectory() {
    throw new Error("当前运行环境不支持共享目录浏览");
  },
  async resolveSharedFile() {
    throw new Error("当前运行环境不支持共享目录拉取");
  }
};

const filePickerRef = ref(null);
const folderPickerRef = ref(null);
const scanImagePickerRef = ref(null);
const scannerVideoRef = ref(null);
const manualCopyDialog = ref(null);
const manualCopyText = ref("");
const P2P_CHANNEL_OPEN_TIMEOUT_MS = 20000;
const RESUME_NEGOTIATION_TIMEOUT_MS = 1500;
const TRANSFER_SEND_WINDOW_HIGH_WATERMARK = 512 * 1024;
const TRANSFER_SEND_WINDOW_LOW_WATERMARK = 128 * 1024;
const TRANSFER_SEND_YIELD_CHUNK_INTERVAL = 16;

const qrPairingState = reactive({
  supported: false,
  supportChecked: false,
  active: false,
  starting: false,
  scanningImage: false,
  error: ""
});

function createConnectionFeedback(payload = {}) {
  return {
    level: payload.level ?? "neutral",
    title: payload.title ?? "准备就绪",
    message: payload.message ?? "",
    hint: payload.hint ?? ""
  };
}

function createConnectionDiagnostics(payload = {}) {
  return {
    available: Boolean(payload.available),
    refreshing: Boolean(payload.refreshing),
    route: payload.route || "unknown",
    selectedCandidatePairId: payload.selectedCandidatePairId || "",
    candidatePairState: payload.candidatePairState || "",
    localCandidateType: payload.localCandidateType || "",
    remoteCandidateType: payload.remoteCandidateType || "",
    localCandidateAddress: payload.localCandidateAddress || "",
    remoteCandidateAddress: payload.remoteCandidateAddress || "",
    localNetworkType: payload.localNetworkType || "",
    remoteNetworkType: payload.remoteNetworkType || "",
    transportProtocol: payload.transportProtocol || "",
    currentRoundTripTimeMs: Number.isFinite(payload.currentRoundTripTimeMs) ? payload.currentRoundTripTimeMs : null,
    bytesSent: Number(payload.bytesSent) || 0,
    bytesReceived: Number(payload.bytesReceived) || 0,
    channelBufferedAmount: Number(payload.channelBufferedAmount) || 0,
    channelOpen: Boolean(payload.channelOpen),
    observedLocalCandidateTypes: Array.isArray(payload.observedLocalCandidateTypes)
      ? payload.observedLocalCandidateTypes
      : [],
    observedRemoteCandidateTypes: Array.isArray(payload.observedRemoteCandidateTypes)
      ? payload.observedRemoteCandidateTypes
      : [],
    lastUpdatedAt: Number(payload.lastUpdatedAt) || 0
  };
}

function createSignalProbeState(payload = {}) {
  return {
    checking: Boolean(payload.checking),
    checkedAt: Number(payload.checkedAt) || 0,
    checkedSignalUrl: payload.checkedSignalUrl || "",
    reachable: Boolean(payload.reachable),
    endpoints: {
      health: payload.endpoints?.health || "",
      version: payload.endpoints?.version || "",
      iceConfig: payload.endpoints?.iceConfig || ""
    },
    health: {
      ok: Boolean(payload.health?.ok),
      status: Number(payload.health?.status) || 0,
      statusText: payload.health?.statusText || "",
      error: payload.health?.error || ""
    },
    version: {
      ok: Boolean(payload.version?.ok),
      status: Number(payload.version?.status) || 0,
      version: payload.version?.version || "",
      error: payload.version?.error || ""
    },
    iceConfig: {
      ok: Boolean(payload.iceConfig?.ok),
      status: Number(payload.iceConfig?.status) || 0,
      stunUrls: Array.isArray(payload.iceConfig?.stunUrls) ? payload.iceConfig.stunUrls : [],
      error: payload.iceConfig?.error || ""
    }
  };
}

const state = reactive({
  appName: "墨盒轻传",
  deviceName: "",
  peerId: generateClientId(),
  defaultSignalUrl: "",
  signalUrl: "",
  roomCode: "",
  activeRoomCode: "",
  activeRoomSignalUrl: "",
  activeRoomExpiresAt: 0,
  pairingCode: "----",
  signalPort: null,
  lanReceiverActive: false,
  lanReceiverExpiresAt: 0,
  connectionType: "idle",
  connectionState: "idle",
  iceState: "new",
  signalingConnected: false,
  channelReady: false,
  secureChannelReady: false,
  secureChannelAlgorithm: SECURE_CHANNEL_ALGORITHM,
  showAdvanced: false,
  showWebRemoteShare: false,
  autoDownloadReceived: isWebMode,
  webQrMode: "web",
  logs: [],
  nearbyPeers: [],
  pendingLanRequest: null,
  lanLastRefreshedAt: null,
  connectionFeedback: createConnectionFeedback(),
  connectionDiagnostics: createConnectionDiagnostics(),
  signalProbe: createSignalProbeState(),
  currentIceServers: [],
  fileQueue: [],
  dropzoneActive: false,
  outgoingTransfer: null,
  incomingTransfer: null,
  transferHistory: [],
  sharedDirectoryRootPath: "",
  sharedDirectoryName: "",
  sharedDirectoryError: "",
  remoteDirectoryPath: "",
  remoteDirectoryShareName: "",
  remoteDirectoryEntries: [],
  remoteDirectoryLoading: false,
  remoteDirectoryError: "",
  remoteDirectoryLastUpdatedAt: 0,
  remotePullStatus: ""
});

let removePeersListener = () => {};
let removeSignalListener = () => {};
let removeReceiverStateListener = () => {};
let signalingClient = null;
let session = null;
let secureChannel = null;
let activeConnectionAttemptId = null;
let pendingOutgoingResumeRequest = null;
let incomingPersistQueue = Promise.resolve();
let dropzoneDragDepth = 0;
let qrScannerStream = null;
let qrScannerTimer = null;
let qrScannerBusy = false;
let pendingRemoteDirectoryRequestId = "";
let pendingRemotePullRequestId = "";

const httpNotice = computed(() =>
  normalizeSignalUrl(state.activeRoomSignalUrl || state.signalUrl).startsWith("wss:")
    ? "HTTP · 页面未加密"
    : "HTTP · 页面和信令未加密"
);
const canCreateRoom = computed(() => transferCryptoAvailable && Boolean(state.signalUrl));
const canProbeSignalServer = computed(() => Boolean(normalizeSignalUrl(state.signalUrl)) && !state.signalProbe.checking);
const canJoinRoom = computed(() => {
  try {
    const resolved = resolveRoomJoinInput(state.roomCode);
    return transferCryptoAvailable && isValidRoomCode(resolved.roomId) && Boolean(resolved.signalUrl);
  } catch {
    return false;
  }
});
const canSendFile = computed(() => state.channelReady && state.secureChannelReady);
const canRetryFailedTransfer = computed(
  () =>
    Boolean(
      state.channelReady &&
        state.outgoingTransfer?.status === "failed" &&
        (state.outgoingTransfer?.sourceFile || state.outgoingTransfer?.sourcePath)
    )
);
const canUseNativeSave = computed(() => Boolean(nativeDesktopApi?.saveReceivedFile));
const canUseNativeBatchSave = computed(
  () => Boolean(nativeDesktopApi?.pickReceivedDirectory && nativeDesktopApi?.saveReceivedFileToDirectory)
);
const canChooseSharedDirectory = computed(() => Boolean(nativeDesktopApi?.pickSharedDirectory));
const canClearFinishedQueueEntries = computed(() =>
  state.fileQueue.some((entry) => ["completed", "skipped"].includes(entry.status))
);
const receivedTransferHistoryEntries = computed(() =>
  state.transferHistory.filter((entry) => hasReadableTransferPayload(entry))
);
const canExportReceivedHistory = computed(() => receivedTransferHistoryEntries.value.length > 0);
const canClearTransferHistory = computed(() => state.transferHistory.length > 0);
const canRefreshConnectionDiagnostics = computed(
  () => state.connectionType !== "idle" || state.connectionState !== "idle" || state.iceState !== "new"
);
const canCopyConnectionDiagnostics = computed(
  () =>
    Boolean(
      state.connectionDiagnostics.available ||
        state.connectionState !== "idle" ||
        state.signalingConnected ||
        state.activeRoomCode
    )
);
const canCopySignalProbeSummary = computed(() => Boolean(state.signalProbe.checkedAt));
const canBrowseRemoteDirectory = computed(
  () => Boolean(state.channelReady && state.secureChannelReady && !state.remoteDirectoryLoading)
);
const activeRoomInvitePayload = computed(() => {
  if (!state.activeRoomCode || !state.activeRoomSignalUrl) {
    return "";
  }

  try {
    return createRoomInvitePayload({
      roomId: state.activeRoomCode,
      signalUrl: state.activeRoomSignalUrl
    });
  } catch {
    return "";
  }
});
const activeRoomWebShareUrl = computed(() => {
  if (!state.activeRoomCode) {
    return "";
  }

  return buildWebRoomShareUrl({
    roomId: state.activeRoomCode,
    signalUrl: state.activeRoomSignalUrl || state.signalUrl,
    defaultSignalUrl: state.defaultSignalUrl
  });
});
const activeRoomQrPayload = computed(() => {
  if (isWebMode && state.webQrMode === "web" && activeRoomWebShareUrl.value) {
    return activeRoomWebShareUrl.value;
  }

  return activeRoomInvitePayload.value;
});
const activeRoomQrPreview = computed(() => {
  if (!activeRoomQrPayload.value) {
    return {
      svg: "",
      error: ""
    };
  }

  try {
    return {
      svg: createQrCodeSvg(activeRoomQrPayload.value, {
        scale: 6,
        border: 3
      }),
      error: ""
    };
  } catch (error) {
    return {
      svg: "",
      error: error.message
    };
  }
});
const connectionSummary = computed(() => {
  if (state.channelReady && state.secureChannelReady) {
    return {
      label: isPlainHttp ? "文件已加密" : "已加密",
      tone: "ready"
    };
  }

  if (state.channelReady) {
    return {
      label: "加密握手中",
      tone: "pending"
    };
  }

  if (state.connectionType === "failed" || state.connectionState === "failed") {
    return {
      label: "连接失败",
      tone: "error"
    };
  }

  if (["connecting", "checking"].includes(state.connectionState) || state.activeRoomCode) {
    return {
      label: state.connectionType === "idle" ? "等待加入" : "连接中",
      tone: "pending"
    };
  }

  return {
    label: "等待配对",
    tone: "idle"
  };
});
const activeRoomExpiryLabel = computed(() => {
  if (!state.activeRoomExpiresAt) {
    return "未设置";
  }

  const expiresAt = new Date(state.activeRoomExpiresAt);
  return expiresAt.toLocaleTimeString();
});
const activeRoomExpired = computed(() => Boolean(state.activeRoomExpiresAt && state.activeRoomExpiresAt <= Date.now()));
const lanReceiverExpiryLabel = computed(() => {
  if (!state.lanReceiverExpiresAt) {
    return "未开启";
  }

  return new Date(state.lanReceiverExpiresAt).toLocaleTimeString();
});
const lanReceiverExpired = computed(() =>
  Boolean(state.lanReceiverExpiresAt && state.lanReceiverExpiresAt <= Date.now())
);
const signalProbeCheckedLabel = computed(() =>
  state.signalProbe.checkedAt ? formatTimestamp(state.signalProbe.checkedAt) : "尚未检查"
);
const observedLocalCandidateTypesLabel = computed(() =>
  formatObservedCandidateTypes(state.connectionDiagnostics.observedLocalCandidateTypes)
);
const observedRemoteCandidateTypesLabel = computed(() =>
  formatObservedCandidateTypes(state.connectionDiagnostics.observedRemoteCandidateTypes)
);
const signalProbeSummary = computed(() =>
  [
    `信令地址：${state.signalProbe.checkedSignalUrl || normalizeSignalUrl(state.signalUrl) || "--"}`,
    `健康检查：${
      state.signalProbe.health.ok
        ? `${state.signalProbe.health.statusText || "ok"} (${state.signalProbe.health.status})`
        : state.signalProbe.health.error || "--"
    }`,
    `版本：${state.signalProbe.version.ok ? state.signalProbe.version.version || "unknown" : state.signalProbe.version.error || "--"}`,
    `ICE 配置：${
      state.signalProbe.iceConfig.ok
        ? state.signalProbe.iceConfig.stunUrls.join(", ") || "未返回 ICE 地址"
        : state.signalProbe.iceConfig.error || "--"
    }`,
    `最后检查：${signalProbeCheckedLabel.value}`
  ].join("\n")
);
const connectionDiagnosticsRouteLabel = computed(() => localizeConnectionRoute(state.connectionDiagnostics.route));
const connectionDiagnosticsLastUpdatedLabel = computed(() =>
  state.connectionDiagnostics.lastUpdatedAt ? formatTimestamp(state.connectionDiagnostics.lastUpdatedAt) : "尚未采集"
);
const connectionDiagnosticsSummary = computed(() =>
  [
    `连接类型：${localizeConnectionType(state.connectionType)}`,
    `连接状态：${localizePeerState(state.connectionState)}`,
    `ICE 状态：${localizePeerState(state.iceState)}`,
    `数据通道：${localizeChannelStatus(state.channelReady)}`,
    `端到端加密：${localizeSecureChannelStatus(state.secureChannelReady, state.channelReady)}`,
    `当前房间：${state.activeRoomCode || "未加入"}`,
    `信令连接：${state.signalingConnected ? "已连接" : "未连接"}`,
    `诊断路径：${connectionDiagnosticsRouteLabel.value}`,
    `本地候选：${localizeCandidateType(state.connectionDiagnostics.localCandidateType)} ${
      state.connectionDiagnostics.localCandidateAddress || ""
    }`.trim(),
    `本地已收集候选：${observedLocalCandidateTypesLabel.value}`,
    `远端候选：${localizeCandidateType(state.connectionDiagnostics.remoteCandidateType)} ${
      state.connectionDiagnostics.remoteCandidateAddress || ""
    }`.trim(),
    `远端已收集候选：${observedRemoteCandidateTypesLabel.value}`,
    `候选对状态：${state.connectionDiagnostics.candidatePairState || "--"}`,
    `传输协议：${state.connectionDiagnostics.transportProtocol || "--"}`,
    `往返时延：${formatLatency(state.connectionDiagnostics.currentRoundTripTimeMs)}`,
    `缓冲区：${formatBytes(state.connectionDiagnostics.channelBufferedAmount)}`,
    `已发送 / 已接收：${formatBytes(state.connectionDiagnostics.bytesSent)} / ${formatBytes(
      state.connectionDiagnostics.bytesReceived
    )}`,
    `ICE Server 数量：${state.currentIceServers.length}`,
    `最后刷新：${connectionDiagnosticsLastUpdatedLabel.value}`
  ].join("\n")
);
const connectionAdvisor = computed(() =>
  analyzeConnectionAdvisor({
    connectionType: state.connectionType,
    connectionState: state.connectionState,
    iceState: state.iceState,
    channelReady: state.channelReady,
    secureChannelReady: state.secureChannelReady,
    signalingConnected: state.signalingConnected,
    activeRoomCode: state.activeRoomCode,
    activeRoomExpired: activeRoomExpired.value,
    currentIceServers: state.currentIceServers,
    connectionDiagnostics: state.connectionDiagnostics,
    signalProbe: state.signalProbe
  })
);
const fileQueueSummary = computed(() => ({
  queued: state.fileQueue.filter((entry) => entry.status === "queued").length,
  sending: state.fileQueue.filter((entry) => entry.status === "sending").length,
  completed: state.fileQueue.filter((entry) => entry.status === "completed").length,
  failed: state.fileQueue.filter((entry) => entry.status === "failed").length,
  skipped: state.fileQueue.filter((entry) => entry.status === "skipped").length
}));
const outgoingProgress = computed(() => progressPercent(state.outgoingTransfer?.sentBytes, state.outgoingTransfer?.size));
const incomingProgress = computed(() =>
  progressPercent(state.incomingTransfer?.receivedBytes, state.incomingTransfer?.size)
);
const dropzoneTitle = computed(() => {
  if (!canSendFile.value) {
    return state.channelReady ? "正在加密…" : "配对后可发送";
  }

  return state.dropzoneActive ? "松开发送" : "拖入文件或文件夹";
});
const remoteDirectoryBreadcrumbs = computed(() => {
  const pathValue = normalizeDirectoryPath(state.remoteDirectoryPath);
  if (!pathValue) {
    return [
      {
        label: "/",
        path: ""
      }
    ];
  }

  const breadcrumbs = [
    {
      label: "/",
      path: ""
    }
  ];
  const segments = pathValue.split("/");

  for (let index = 0; index < segments.length; index += 1) {
    breadcrumbs.push({
      label: segments[index],
      path: segments.slice(0, index + 1).join("/")
    });
  }

  return breadcrumbs;
});

function addLog(message) {
  state.logs.unshift({
    id: `${Date.now()}-${Math.random()}`,
    at: new Date().toLocaleTimeString(),
    message
  });
  state.logs.splice(40);
}

function formatTimestamp(timestamp) {
  if (!timestamp) {
    return "从未";
  }

  return new Date(timestamp).toLocaleTimeString();
}

function applyLanReceiverState(payload = {}) {
  state.lanReceiverActive = Boolean(payload.active);
  state.pairingCode = state.lanReceiverActive ? payload.pairingCode || "----" : "----";
  state.signalPort = state.lanReceiverActive ? Number(payload.signalPort) || null : null;
  state.lanReceiverExpiresAt = state.lanReceiverActive ? Number(payload.expiresAt) || 0 : 0;
}

function isLanPeerExpired(peer) {
  return Boolean(peer?.expiresAt && Number(peer.expiresAt) <= Date.now());
}

function localizeSharedEntryType(value) {
  switch (value) {
    case "directory":
      return "目录";
    case "file":
      return "文件";
    default:
      return value || "--";
  }
}

function formatSharedEntryMeta(entry) {
  if (!entry) {
    return "--";
  }

  const parts = [localizeSharedEntryType(entry.entryType)];
  if (entry.entryType === "file") {
    parts.push(formatBytes(entry.size));
  }
  if (entry.mimeType) {
    parts.push(entry.mimeType);
  }
  if (entry.modifiedAt) {
    parts.push(new Date(entry.modifiedAt).toLocaleString());
  }

  return parts.join(" · ");
}

function clearActiveRemoteRoom() {
  state.activeRoomCode = "";
  state.activeRoomSignalUrl = "";
  state.activeRoomExpiresAt = 0;
}

function progressPercent(current, total) {
  if (!current || !total) {
    return 0;
  }

  return Math.min(100, Number(((current / total) * 100).toFixed(2)));
}

function rememberTransfer(entry) {
  state.transferHistory.unshift(entry);
  const removedEntries = state.transferHistory.splice(20);

  for (const removedEntry of removedEntries) {
    if (removedEntry?.downloadUrl) {
      URL.revokeObjectURL(removedEntry.downloadUrl);
    }

    if (removedEntry?.cachedLocally && removedEntry?.id) {
      void deletePersistedReceivedFile(removedEntry.id).catch((error) => {
        addLog(`清理旧的接收缓存失败：${error.message}`);
      });
    }
  }

  persistTransferHistoryEntries(state.transferHistory);
}

function findTransferHistoryEntry(entryId) {
  return state.transferHistory.find((entry) => entry.id === entryId) ?? null;
}

function updateTransferHistoryEntry(entryId, patch = {}) {
  const entry = findTransferHistoryEntry(entryId);
  if (!entry) {
    return null;
  }

  Object.assign(entry, patch);
  persistTransferHistoryEntries(state.transferHistory);
  return entry;
}

function restorePersistedTransferHistory() {
  const restoredEntries = loadPersistedTransferHistoryEntries();
  if (restoredEntries.length === 0) {
    return 0;
  }

  state.transferHistory = restoredEntries;
  persistTransferHistoryEntries(state.transferHistory);
  return restoredEntries.length;
}

function clearTransferHistory() {
  if (state.transferHistory.length === 0) {
    return;
  }

  for (const entry of state.transferHistory) {
    if (entry?.downloadUrl && entry.downloadUrl !== state.incomingTransfer?.downloadUrl) {
      URL.revokeObjectURL(entry.downloadUrl);
    }

    if (entry?.cachedLocally && entry?.id) {
      void deletePersistedReceivedFile(entry.id).catch((error) => {
        addLog(`删除接收缓存失败：${error.message}`);
      });
    }
  }

  state.transferHistory = [];
  clearPersistedTransferHistoryEntries();
  addLog("已清空本地传输记录");
  ElMessage.success("已清空传输记录");
}

function hasReadableTransferPayload(transfer) {
  return Boolean(transfer?.downloadUrl || (transfer?.direction === "received" && transfer?.cachedLocally));
}

function normalizeQueuedFileInput(input) {
  if (!input) {
    return null;
  }

  const file = input.file ?? input;
  if (!file || typeof file.name !== "string" || file.name.length === 0) {
    return null;
  }

  return {
    file,
    relativePath: normalizeTransferRelativePath(input.relativePath ?? file.webkitRelativePath, file.name)
  };
}

function createQueuedFileEntry(input) {
  const normalized = normalizeQueuedFileInput(input);
  if (!normalized) {
    return null;
  }

  return {
    id: generateClientId(),
    file: normalized.file,
    name: normalized.file.name,
    relativePath: normalized.relativePath,
    size: normalized.file.size,
    mimeType: normalized.file.type || "application/octet-stream",
    sourcePath: typeof normalized.file.path === "string" ? normalized.file.path : "",
    status: "queued",
    error: "",
    lastUpdatedAt: Date.now()
  };
}

function createOutgoingTransferState(payload) {
  return {
    id: payload.id ?? "",
    name: payload.name,
    relativePath: normalizeTransferRelativePath(payload.relativePath, payload.name),
    size: payload.size,
    mimeType: payload.mimeType || "application/octet-stream",
    sentBytes: payload.sentBytes ?? 0,
    sha256: payload.sha256 ?? "",
    status: payload.status,
    statusDetail: payload.statusDetail ?? "",
    error: payload.error ?? "",
    startedAt: payload.startedAt ?? Date.now(),
    speedBps: payload.speedBps ?? 0,
    remainingSeconds: payload.remainingSeconds ?? null,
    sourceFile: payload.sourceFile ?? null,
    sourcePath: payload.sourcePath ?? "",
    queueEntryId: payload.queueEntryId ?? "",
    currentChunk: payload.currentChunk ?? 0,
    totalChunks: payload.totalChunks ?? 0,
    resumedBytes: payload.resumedBytes ?? 0,
    resumeFromChunk: payload.resumeFromChunk ?? 0
  };
}

function formatTransferPathLabel(payload) {
  return normalizeTransferRelativePath(payload?.relativePath, payload?.name ?? "");
}

function hasExtraRelativePath(payload) {
  const relativePath = formatTransferPathLabel(payload);
  return Boolean(relativePath && relativePath !== (payload?.name ?? ""));
}

function normalizeDirectoryPath(value) {
  return normalizeTransferRelativePath(value, "");
}

function createQueueEntryFromSharedFileDescriptor(descriptor) {
  return {
    id: generateClientId(),
    file: null,
    name: descriptor.name,
    relativePath: normalizeTransferRelativePath(descriptor.relativePath, descriptor.name),
    size: Number(descriptor.size) || 0,
    mimeType: descriptor.mimeType || "application/octet-stream",
    sourcePath: descriptor.filePath || "",
    status: "queued",
    error: "",
    lastUpdatedAt: Date.now()
  };
}

function resetRemoteDirectoryBrowser() {
  pendingRemoteDirectoryRequestId = "";
  pendingRemotePullRequestId = "";
  state.remoteDirectoryLoading = false;
  state.remoteDirectoryPath = "";
  state.remoteDirectoryShareName = "";
  state.remoteDirectoryEntries = [];
  state.remoteDirectoryError = "";
  state.remoteDirectoryLastUpdatedAt = 0;
  state.remotePullStatus = "";
}

function resolveRoomJoinInput(value) {
  const raw = String(value ?? "").trim();
  const currentSignalUrl = normalizeSignalUrl(state.signalUrl);

  if (!raw) {
    return {
      roomId: "",
      signalUrl: currentSignalUrl,
      inviteMode: false
    };
  }

  if (isValidRoomCode(raw)) {
    return {
      roomId: normalizeRoomCode(raw),
      signalUrl: currentSignalUrl,
      inviteMode: false
    };
  }

  const invite = parseRoomInvitePayload(raw);
  return {
    roomId: invite.roomId,
    signalUrl: normalizeSignalUrl(invite.signalUrl || currentSignalUrl),
    inviteMode: true
  };
}

function isFileDragEvent(event) {
  return Array.from(event?.dataTransfer?.types ?? []).includes("Files");
}

function resetDropzoneState() {
  dropzoneDragDepth = 0;
  state.dropzoneActive = false;
}

async function refreshQrScannerSupport() {
  qrPairingState.error = "";

  try {
    qrPairingState.supported = await isQrCodeDetectionSupported();
  } catch {
    qrPairingState.supported = false;
  } finally {
    qrPairingState.supportChecked = true;
  }
}

function clearQrScannerTimer() {
  if (qrScannerTimer) {
    clearTimeout(qrScannerTimer);
    qrScannerTimer = null;
  }
}

function stopQrScanner() {
  clearQrScannerTimer();
  qrScannerBusy = false;

  if (scannerVideoRef.value) {
    scannerVideoRef.value.pause?.();
    scannerVideoRef.value.srcObject = null;
  }

  if (qrScannerStream) {
    for (const track of qrScannerStream.getTracks()) {
      track.stop();
    }
    qrScannerStream = null;
  }

  qrPairingState.active = false;
  qrPairingState.starting = false;
}

function resolveCameraAccessError(error) {
  switch (error?.name) {
    case "NotAllowedError":
    case "PermissionDeniedError":
      return "摄像头权限被拒绝，请在桌面端授权后重试。";
    case "NotFoundError":
    case "DevicesNotFoundError":
      return "未检测到可用摄像头，请改用二维码图片识别。";
    case "NotReadableError":
    case "TrackStartError":
      return "摄像头当前被其他应用占用，请关闭后重试。";
    default:
      return error?.message || "摄像头启动失败";
  }
}

function scheduleQrScannerDetection(delayMs = 160) {
  clearQrScannerTimer();
  if (!qrPairingState.active) {
    return;
  }

  qrScannerTimer = window.setTimeout(async () => {
    if (!qrPairingState.active || qrScannerBusy || !scannerVideoRef.value) {
      scheduleQrScannerDetection(delayMs);
      return;
    }

    qrScannerBusy = true;

    try {
      const payload = await detectQrCode(scannerVideoRef.value);
      await applyScannedRoomJoin(payload, "摄像头扫码");
      return;
    } catch (error) {
      if (error.message !== "未识别到二维码") {
        qrPairingState.error = error.message;
      }
    } finally {
      qrScannerBusy = false;
    }

    scheduleQrScannerDetection(delayMs);
  }, delayMs);
}

async function startQrScanner() {
  if (!qrPairingState.supportChecked) {
    await refreshQrScannerSupport();
  }

  if (!qrPairingState.supported) {
    throw new Error("当前桌面端内核暂不支持二维码识别，请先复制邀请串加入。");
  }

  if (!cameraAvailable) {
    throw new Error("当前运行环境不支持摄像头访问。");
  }

  stopQrScanner();
  qrPairingState.error = "";
  qrPairingState.starting = true;
  qrPairingState.active = true;

  await nextTick();

  try {
    qrScannerStream = await navigator.mediaDevices.getUserMedia({
      audio: false,
      video: {
        facingMode: {
          ideal: "environment"
        }
      }
    });

    if (!scannerVideoRef.value) {
      throw new Error("扫码预览控件未就绪");
    }

    scannerVideoRef.value.srcObject = qrScannerStream;
    await scannerVideoRef.value.play?.();

    scheduleQrScannerDetection();
  } catch (error) {
    stopQrScanner();
    qrPairingState.error = resolveCameraAccessError(error);
    throw new Error(qrPairingState.error);
  } finally {
    qrPairingState.starting = false;
  }
}

async function triggerQrImagePicker() {
  if (!qrPairingState.supportChecked) {
    await refreshQrScannerSupport();
  }

  if (!qrPairingState.supported) {
    throw new Error("当前桌面端内核暂不支持二维码识别，请先复制邀请串加入。");
  }

  scanImagePickerRef.value?.click();
}

async function applyScannedRoomJoin(rawValue, sourceLabel) {
  const payload = String(rawValue ?? "").trim();
  const resolved = resolveRoomJoinInput(payload);

  if (!isValidRoomCode(resolved.roomId)) {
    throw new Error("二维码内容不是有效的房间号或邀请串");
  }

  qrPairingState.error = "";
  state.roomCode = payload;
  addLog(`已通过${sourceLabel}识别房间 ${resolved.roomId}`);
  stopQrScanner();

  await joinRemoteRoom();
  ElMessage.success(`已通过${sourceLabel}导入并发起加入房间 ${resolved.roomId}`);
}

async function onQrImageSelected(event) {
  const input = event?.target;
  const file = input?.files?.[0];
  if (input && "value" in input) {
    input.value = "";
  }

  if (!file) {
    return;
  }

  qrPairingState.error = "";
  qrPairingState.scanningImage = true;
  let detectableImage = null;

  try {
    detectableImage = await loadQrDetectableImage(file);
    const payload = await detectQrCode(detectableImage);
    await applyScannedRoomJoin(payload, "二维码图片");
  } catch (error) {
    qrPairingState.error = error.message;
    addLog(error.message);
    ElMessage.error(error.message);
  } finally {
    detectableImage?.close?.();
    qrPairingState.scanningImage = false;
  }
}

async function copyTextToClipboard(text, successMessage, logMessage = successMessage) {
  if (!text) {
    throw new Error("没有可复制的内容");
  }

  if (await tryCopyText(text)) {
    addLog(logMessage);
    ElMessage.success(successMessage);
    return;
  }

  manualCopyText.value = text;
  await nextTick();
  manualCopyDialog.value.showModal();
}

function hasQueuedEntries() {
  return state.fileQueue.some((entry) => entry.status === "queued");
}

function findQueueEntry(entryId) {
  return state.fileQueue.find((entry) => entry.id === entryId) ?? null;
}

function updateQueueEntry(entryId, patch = {}) {
  const entry = findQueueEntry(entryId);
  if (!entry) {
    return null;
  }

  Object.assign(entry, patch, {
    lastUpdatedAt: Date.now()
  });
  persistOutgoingQueueEntries(state.fileQueue);
  return entry;
}

function syncPersistedOutgoingQueue() {
  persistOutgoingQueueEntries(state.fileQueue);
}

async function restorePersistedOutgoingQueue() {
  const restoredEntries = loadPersistedOutgoingQueueEntries();
  if (restoredEntries.length === 0) {
    return 0;
  }

  state.fileQueue.push(...restoredEntries);
  syncPersistedOutgoingQueue();
  return restoredEntries.length;
}

async function resolveQueueEntrySource(queueEntry) {
  if (queueEntry?.file && typeof queueEntry.file.arrayBuffer === "function") {
    return {
      file: queueEntry.file,
      size: queueEntry.file.size,
      mimeType: queueEntry.file.type || queueEntry.mimeType || "application/octet-stream"
    };
  }

  if (!queueEntry?.sourcePath) {
    throw new Error("队列中的文件来源不可恢复，请重新选择本地文件");
  }

  if (typeof desktopApi.restoreQueuedSourceFile !== "function") {
    throw new Error("当前运行环境不支持恢复上次排队的发送文件");
  }

  const restored = await desktopApi.restoreQueuedSourceFile({
    filePath: queueEntry.sourcePath
  });

  return {
    buffer: restored?.buffer,
    size: Number(restored?.size) || queueEntry.size,
    mimeType: queueEntry.mimeType || "application/octet-stream"
  };
}

function localizeConnectionType(value) {
  switch (value) {
    case "lan":
      return "局域网直连";
    case "p2p":
      return "公网 P2P";
    case "failed":
      return "连接失败";
    case "idle":
      return "空闲";
    default:
      return value || "--";
  }
}

function localizePeerState(value) {
  switch (value) {
    case "new":
      return "新建";
    case "connecting":
      return "连接中";
    case "connected":
      return "已连接";
    case "disconnected":
      return "已断开";
    case "failed":
      return "失败";
    case "closed":
      return "已关闭";
    case "checking":
      return "检查中";
    case "completed":
      return "已完成";
    default:
      return value || "--";
  }
}

function localizeTransferStatus(value) {
  switch (value) {
    case "queued":
      return "排队中";
    case "hashing":
      return "计算校验中";
    case "negotiating":
      return "协商中";
    case "sending":
      return "发送中";
    case "receiving":
      return "接收中";
    case "verifying":
      return "校验中";
    case "completed":
      return "已完成";
    case "failed":
      return "失败";
    case "skipped":
      return "已跳过";
    default:
      return value || "--";
  }
}

function localizeTransferDirection(value) {
  switch (value) {
    case "sent":
      return "已发送";
    case "received":
      return "已接收";
    default:
      return value || "--";
  }
}

function localizeCandidateType(value) {
  switch (value) {
    case "host":
      return "host";
    case "srflx":
      return "srflx";
    case "prflx":
      return "prflx";
    case "relay":
      return "relay";
    default:
      return value || "--";
  }
}

function localizeConnectionRoute(value) {
  switch (value) {
    case "lan_host":
      return "局域网 host↔host";
    case "public_p2p":
      return "公网打洞直连";
    case "turn_relay":
      return "TURN 中继";
    case "direct_unknown":
      return "传输路径待确认";
    default:
      return "尚未拿到已选路径";
  }
}

function localizeAdvisorLevel(level) {
  switch (level) {
    case "success":
      return "已打通";
    case "info":
      return "进行中";
    case "warning":
      return "需排查";
    case "error":
      return "失败";
    default:
      return "待开始";
  }
}

function localizeChannelStatus(isReady) {
  return isReady ? "通道已打开" : "通道未打开";
}

function localizeSecureChannelStatus(isReady, channelReady) {
  if (!channelReady) {
    return "端到端加密未开始";
  }

  return isReady ? "端到端加密已就绪" : "端到端加密协商中";
}

function connectionLabel(mode) {
  return mode === "lan" ? "局域网直连" : "公网 P2P";
}

function formatLatency(latencyMs) {
  if (!Number.isFinite(latencyMs) || latencyMs < 0) {
    return "--";
  }

  return `${latencyMs} ms`;
}

function formatObservedCandidateTypes(candidateTypes = []) {
  if (!Array.isArray(candidateTypes) || candidateTypes.length === 0) {
    return "未观察到";
  }

  return candidateTypes.join(" / ");
}

function defaultFailureHint(mode) {
  if (mode === "lan") {
    return "确认两台设备在同一 WiFi、两端都已开启接收器，并允许本机局域网访问与防火墙放行。";
  }

  return "检查信令地址和网络，必要时配置 TURN。";
}

function setConnectionFeedback(payload = {}) {
  state.connectionFeedback = createConnectionFeedback(payload);
}

function beginConnectionAttempt(mode, payload = {}) {
  activeConnectionAttemptId = generateClientId();
  setConnectionFeedback({
    level: "info",
    title: payload.title ?? `${connectionLabel(mode)}连接中`,
    message: payload.message ?? "正在连接对端设备...",
    hint: payload.hint ?? defaultFailureHint(mode)
  });
  return activeConnectionAttemptId;
}

function updateConnectionAttempt(attemptId, payload = {}) {
  if (!attemptId || activeConnectionAttemptId !== attemptId) {
    return;
  }

  setConnectionFeedback({
    level: payload.level ?? state.connectionFeedback.level,
    title: payload.title ?? state.connectionFeedback.title,
    message: payload.message ?? state.connectionFeedback.message,
    hint: payload.hint ?? state.connectionFeedback.hint
  });
}

function completeConnectionAttempt(mode, payload = {}) {
  activeConnectionAttemptId = null;
  setConnectionFeedback({
    level: "success",
    title: payload.title ?? `${connectionLabel(mode)}已连接`,
    message: payload.message ?? "数据通道已就绪，可以开始传文件。",
    hint: payload.hint ?? filePrivacyNotice
  });
}

function failConnectionAttempt(mode, message, hint = defaultFailureHint(mode)) {
  activeConnectionAttemptId = null;
  state.connectionType = "failed";
  setConnectionFeedback({
    level: "error",
    title: `${connectionLabel(mode)}失败`,
    message,
    hint
  });
  addLog(`${connectionLabel(mode)}失败：${message}`);
}

function failConnectionAttemptIfActive(attemptId, mode, message, hint = defaultFailureHint(mode)) {
  if (!attemptId || activeConnectionAttemptId !== attemptId) {
    return;
  }

  failConnectionAttempt(mode, message, hint);
}

function clearPendingOutgoingResumeRequest(error = null) {
  if (!pendingOutgoingResumeRequest) {
    return;
  }

  const pending = pendingOutgoingResumeRequest;
  clearTimeout(pending.timeoutId);
  pendingOutgoingResumeRequest = null;

  if (error && pending.reject) {
    pending.reject(error);
  }
}

async function waitForResumeRequest(manifest, timeoutMs = RESUME_NEGOTIATION_TIMEOUT_MS) {
  clearPendingOutgoingResumeRequest();
  const fingerprint = buildTransferFingerprint(manifest);

  return new Promise((resolve, reject) => {
    pendingOutgoingResumeRequest = {
      fingerprint,
      timeoutId: setTimeout(() => {
        pendingOutgoingResumeRequest = null;
        resolve({
          resumeFromChunk: 0,
          receivedBytes: 0
        });
      }, timeoutMs),
      resolve: (payload) => {
        clearPendingOutgoingResumeRequest();
        resolve(payload);
      },
      reject
    };
  });
}

function consumeResumeRequest(payload) {
  if (!pendingOutgoingResumeRequest) {
    addLog("已忽略未预期的续传请求");
    return;
  }

  if (buildTransferFingerprint(payload) !== pendingOutgoingResumeRequest.fingerprint) {
    addLog("已忽略与当前文件不匹配的续传请求");
    return;
  }

  pendingOutgoingResumeRequest.resolve(payload);
}

function createResumeAckPayload(manifest, resumeFromChunk, receivedBytes) {
  return {
    kind: TRANSFER_CONTROL_KINDS.FILE_RESUME_ACK,
    transferId: manifest.id,
    name: manifest.name,
    relativePath: manifest.relativePath,
    size: manifest.size,
    sha256: manifest.sha256,
    resumeFromChunk,
    receivedBytes
  };
}

function updateOutgoingStatusDetail(detail) {
  if (state.outgoingTransfer) {
    state.outgoingTransfer.statusDetail = detail;
  }
}

function updateIncomingStatusDetail(detail) {
  if (state.incomingTransfer) {
    state.incomingTransfer.statusDetail = detail;
  }
}

function updateSecureChannelState(isReady, algorithm = SECURE_CHANNEL_ALGORITHM) {
  state.secureChannelReady = isReady;
  state.secureChannelAlgorithm = algorithm || SECURE_CHANNEL_ALGORITHM;
}

async function sendSecureHello(isActive) {
  if (!session || !secureChannel) {
    return;
  }

  const cryptoPayload = await secureChannel.createHelloPayload();
  if (!isActive()) return;
  session.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.HELLO,
    deviceName: state.deviceName,
    sentAt: Date.now(),
    crypto: cryptoPayload
  });
}

async function handleSecureHello(payload, isActive) {
  if (!payload?.crypto) {
    throw new Error("对端未提供端到端加密握手信息");
  }

  if (!secureChannel) {
    secureChannel = new SecureChannel();
  }

  await secureChannel.acceptHelloPayload(payload.crypto);

  if (!isActive() || !secureChannel.isReady() || state.secureChannelReady) {
    return;
  }

  updateSecureChannelState(true, payload.crypto.algorithm);
  addLog(`端到端加密已就绪：${payload.crypto.algorithm}`);
  completeConnectionAttempt(state.connectionType, {
    message: "端到端加密已就绪，可以互传文件。"
  });

  if (hasQueuedEntries()) {
    void runWithToast(processQueuedFiles);
  }
}

async function yieldToMainThread() {
  await new Promise((resolve) => {
    if (typeof window !== "undefined" && typeof window.requestAnimationFrame === "function") {
      window.requestAnimationFrame(() => resolve());
      return;
    }

    setTimeout(resolve, 0);
  });
}

function enqueueIncomingChunkPersistence(manifest, chunkIndex, buffer) {
  const manifestSnapshot = {
    name: manifest.name,
    relativePath: manifest.relativePath,
    size: manifest.size,
    mimeType: manifest.mimeType,
    chunkSize: manifest.chunkSize,
    totalChunks: manifest.totalChunks,
    sha256: manifest.sha256
  };

  incomingPersistQueue = incomingPersistQueue
    .catch(() => {})
    .then(() => persistIncomingChunk(manifestSnapshot, chunkIndex, buffer))
    .catch((error) => {
      addLog(`写入续传缓存分片失败：${error.message}`);
    });
}

async function flushIncomingPersistQueue() {
  await incomingPersistQueue.catch(() => {});
}

function prepareIncomingTransferForResumeAck(payload) {
  if (!state.incomingTransfer) {
    addLog("收到续传确认，但当前没有活跃的接收任务");
    return;
  }

  if (buildTransferFingerprint(state.incomingTransfer) !== buildTransferFingerprint(payload)) {
    addLog("已忽略与当前接收任务不匹配的续传确认");
    return;
  }

  if (payload.resumeFromChunk > 0 && Array.isArray(state.incomingTransfer.receivedChunks)) {
    const keptChunks = state.incomingTransfer.receivedChunks.slice(0, payload.resumeFromChunk);
    const summary = summarizeReceivedChunks(keptChunks, state.incomingTransfer.size);
    state.incomingTransfer.receivedChunks = keptChunks;
    state.incomingTransfer.receivedBytes = summary.receivedBytes;
    state.incomingTransfer.resumeFromChunk = payload.resumeFromChunk;
    state.incomingTransfer.resumedBytes = summary.receivedBytes;
    state.incomingTransfer.currentChunk = payload.resumeFromChunk;
    state.incomingTransfer.totalChunks = state.incomingTransfer.totalChunks || payload.resumeFromChunk;
    addLog(`继续接收 ${formatTransferPathLabel(state.incomingTransfer)}，已复用 ${formatBytes(summary.receivedBytes)}`);
    updateIncomingStatusDetail(`从 ${formatBytes(summary.receivedBytes)} 处继续接收`);
  } else {
    if (state.incomingTransfer.receivedBytes > 0) {
      addLog(`发送端已改为从头重发 ${formatTransferPathLabel(state.incomingTransfer)}`);
    }

    state.incomingTransfer.receivedChunks = [];
    state.incomingTransfer.receivedBytes = 0;
    state.incomingTransfer.resumeFromChunk = 0;
    state.incomingTransfer.resumedBytes = 0;
    state.incomingTransfer.currentChunk = 0;
    updateIncomingStatusDetail("从头开始接收");
  }

  void truncatePersistedIncomingTransfer(state.incomingTransfer, payload.resumeFromChunk).catch((error) => {
    addLog(`同步续传缓存状态失败：${error.message}`);
  });

  state.incomingTransfer.id = payload.transferId;
  state.incomingTransfer.status = "receiving";
  state.incomingTransfer.error = "";
  state.incomingTransfer.startedAt = Date.now();
  state.incomingTransfer.speedBps = 0;
  state.incomingTransfer.remainingSeconds = estimateRemainingSeconds(
    state.incomingTransfer.receivedBytes,
    state.incomingTransfer.size,
    state.incomingTransfer.speedBps
  );
}

function updateTransferMetrics(transfer, completedBytes) {
  if (!transfer || !transfer.startedAt) {
    return;
  }

  const elapsedMs = Math.max(1, Date.now() - transfer.startedAt);
  const bytesPerSecond = (completedBytes * 1000) / elapsedMs;
  transfer.speedBps = bytesPerSecond;
  transfer.remainingSeconds = estimateRemainingSeconds(completedBytes, transfer.size, bytesPerSecond);
}

function revokeTransferUrls() {
  if (state.incomingTransfer?.downloadUrl) {
    URL.revokeObjectURL(state.incomingTransfer.downloadUrl);
  }

  for (const entry of state.transferHistory) {
    if (entry.downloadUrl) {
      URL.revokeObjectURL(entry.downloadUrl);
    }
  }
}

function markTransferFailed(reason) {
  if (state.outgoingTransfer && ["hashing", "negotiating", "sending"].includes(state.outgoingTransfer.status)) {
    state.outgoingTransfer.status = "failed";
    state.outgoingTransfer.error = reason;
    updateQueueEntry(state.outgoingTransfer.queueEntryId, {
      status: "failed",
      error: reason
    });
  }

  if (state.incomingTransfer && ["negotiating", "receiving", "verifying"].includes(state.incomingTransfer.status)) {
    state.incomingTransfer.status = "failed";
    state.incomingTransfer.error = reason;
  }
}

function resetConnectionDiagnostics() {
  state.connectionDiagnostics = createConnectionDiagnostics();
}

function resetSession() {
  clearPendingOutgoingResumeRequest(new Error("续传协商过程中连接已关闭"));

  if (session) {
    session.close();
    session = null;
  }

  if (secureChannel) {
    secureChannel.reset();
    secureChannel = null;
  }

  state.channelReady = false;
  updateSecureChannelState(false, SECURE_CHANNEL_ALGORITHM);
  state.connectionType = "idle";
  state.connectionState = "idle";
  state.iceState = "new";
  resetConnectionDiagnostics();
  resetRemoteDirectoryBrowser();
  markTransferFailed("连接已关闭");
}

async function refreshConnectionDiagnostics(options = {}) {
  const { silent = false } = options;
  if (!session) {
    resetConnectionDiagnostics();
    return;
  }

  state.connectionDiagnostics.refreshing = true;

  try {
    const diagnostics = await session.getConnectionDiagnostics();
    state.connectionDiagnostics = createConnectionDiagnostics({
      ...diagnostics,
      refreshing: false,
      lastUpdatedAt: Date.now()
    });
  } catch (error) {
    state.connectionDiagnostics.refreshing = false;
    if (!silent) {
      throw new Error(`刷新连接诊断失败：${error.message}`);
    }
  }
}

async function copyConnectionDiagnostics() {
  await copyTextToClipboard(connectionDiagnosticsSummary.value, "已复制连接诊断");
}

async function runSignalProbe() {
  const normalizedSignalUrl = normalizeSignalUrl(state.signalUrl);
  if (!normalizedSignalUrl) {
    throw new Error("请先填写可用的信令地址");
  }

  state.signalProbe = createSignalProbeState({
    ...state.signalProbe,
    checking: true,
    checkedSignalUrl: normalizedSignalUrl
  });

  const probeResult = await probeSignalServer(normalizedSignalUrl);
  state.signalProbe = createSignalProbeState({
    ...probeResult,
    checking: false,
    checkedSignalUrl: normalizedSignalUrl
  });

  if (!probeResult.reachable) {
    addLog(`信令服务检查失败：${normalizedSignalUrl}`);
    ElMessage.warning("信令服务不可达，请检查地址、端口或跨域配置");
    return;
  }

  addLog(`信令服务检查完成：${normalizedSignalUrl}`);
  ElMessage.success("信令服务检查完成");
}

async function copySignalProbeSummary() {
  await copyTextToClipboard(signalProbeSummary.value, "已复制信令检查结果");
}

function bindSession(nextSession, connectionType) {
  resetSession();
  session = nextSession;
  secureChannel = new SecureChannel();
  state.connectionType = connectionType;
  const isActive = () => session === nextSession && state.channelReady;

  session.addEventListener("connection-state", (event) => {
    if (session !== nextSession) return;
    state.connectionState = event.detail;
    addLog(`连接状态：${localizePeerState(event.detail)}`);
    void refreshConnectionDiagnostics({
      silent: true
    });

    if (event.detail === "failed" && !state.channelReady) {
      failConnectionAttempt(connectionType, "WebRTC 对等连接在数据通道就绪前失败。");
    }
  });

  session.addEventListener("ice-state", (event) => {
    if (session !== nextSession) return;
    state.iceState = event.detail;
    void refreshConnectionDiagnostics({
      silent: true
    });

    if (event.detail === "failed" && !state.channelReady) {
      failConnectionAttempt(connectionType, "ICE 协商失败，未能建立连接。");
    }
  });

  session.addEventListener("channel-open", () => {
    if (session !== nextSession) return;
    state.channelReady = true;
    addLog("数据通道已打开");
    void refreshConnectionDiagnostics({
      silent: true
    });
    updateSecureChannelState(false, SECURE_CHANNEL_ALGORITHM);
    updateConnectionAttempt(activeConnectionAttemptId, {
      level: "info",
      title: `${connectionLabel(connectionType)}已连通`,
      message: "数据通道已打开，正在协商端到端加密密钥...",
      hint: "完成加密握手后才会开始发送文件。"
    });
    void sendSecureHello(isActive).catch((error) => {
      if (!isActive()) return;
      failConnectionAttempt(connectionType, `端到端加密握手发送失败：${error.message}`);
    });
  });

  session.addEventListener("channel-close", () => {
    if (session !== nextSession) return;
    const hadOpenChannel = state.channelReady;
    state.channelReady = false;
    updateSecureChannelState(false, SECURE_CHANNEL_ALGORITHM);
    addLog("数据通道已关闭");
    void refreshConnectionDiagnostics({
      silent: true
    });
    markTransferFailed("数据通道已关闭");

    if (!hadOpenChannel) {
      failConnectionAttempt(connectionType, "对端数据通道在连接完成前关闭。");
      return;
    }

    setConnectionFeedback({
      level: "warning",
      title: `${connectionLabel(connectionType)}已断开`,
      message: "当前对端会话已经关闭。",
      hint: "重新选择局域网设备或重新创建/加入房间后，可以再次发起直连。"
    });
  });

  const receive = createPeerMessageHandler({
    isActive,
    onMessage: handlePeerPayload,
    onError(error) {
      addLog(`对端消息处理异常：${error.message}`);
      ElMessage.error(error.message);
    }
  });
  session.addEventListener("channel-message", (event) => {
    void receive(event.detail);
  });
}

async function ensureSignalingClient() {
  state.signalUrl = normalizeSignalUrl(state.signalUrl);

  if (signalingClient?.url && signalingClient.url !== state.signalUrl) {
    disconnectSignaling();
  }

  if (signalingClient) {
    return signalingClient;
  }

  const client = new SignalingClient(state.signalUrl);
  signalingClient = client;

  client.addEventListener("open", () => {
    state.signalingConnected = true;
    addLog("信令已连接");
  });

  client.addEventListener("close", () => {
    state.signalingConnected = false;
    addLog("信令已断开");
  });

  client.addEventListener("message", (event) => {
    void handleSignalMessage(event.detail).catch((error) => {
      addLog(`信令消息处理失败：${error.message}`);
      ElMessage.error(error.message);
    });
  });

  try {
    await client.connect();
  } catch (error) {
    signalingClient = null;
    throw error;
  }

  return client;
}

async function handleSignalMessage(message) {
  const payload = message.payload ?? {};

  switch (message.type) {
    case "room_created":
      state.activeRoomCode = payload.roomId;
      state.activeRoomSignalUrl = normalizeSignalUrl(state.signalUrl);
      state.activeRoomExpiresAt = Number(payload.expiresAt) || 0;
      state.currentIceServers = payload.iceServers ?? [];
      addLog(`房间已创建：${payload.roomId}`);
      setConnectionFeedback({
        level: "info",
        title: "房间已就绪",
        message: `房间 ${payload.roomId} 正在等待另一台设备加入。`,
        hint: "让另一台客户端输入房间号后，会开始公网 P2P 打洞和直连。"
      });
      break;
    case "room_joined":
      state.activeRoomCode = payload.roomId;
      state.activeRoomSignalUrl = normalizeSignalUrl(state.signalUrl);
      state.activeRoomExpiresAt = Number(payload.expiresAt) || 0;
      state.currentIceServers = payload.iceServers ?? [];
      addLog(`已加入房间：${payload.roomId}`);
      setConnectionFeedback({
        level: "info",
        title: "已加入房间",
        message: `已加入房间 ${payload.roomId}，正在等待房主发起连接。`,
        hint: "如果长时间没有进入连接阶段，检查对端是否仍在线。"
      });
      break;
    case "peer_joined":
      addLog(`有设备加入房间 ${payload.roomId}`);
      await createRemoteOffer();
      break;
    case "offer":
      addLog("已收到对端 Offer");
      await acceptRemoteOffer(payload);
      break;
    case "answer":
      addLog("已收到对端 Answer");
      await session.acceptAnswer(payload);
      break;
    case "peer_left":
      addLog(`对端已离开房间 ${payload.roomId}`);
      if (payload.roomClosed) {
        clearActiveRemoteRoom();
      }
      setConnectionFeedback({
        level: "warning",
        title: "对端已离开",
        message: `对端设备已离开房间 ${payload.roomId}。`,
        hint: "重新创建房间或再次加入后，可以重新建立直连。"
      });
      resetSession();
      break;
    case "pong":
      addLog("信令心跳已确认");
      break;
    case "error":
      addLog(`服务端错误：${payload.message}`);
      if (["room_expired", "room_not_found"].includes(payload.code)) {
        clearActiveRemoteRoom();
      }
      ElMessage.error(resolveSignalingErrorMessage(payload));
      break;
    default:
      addLog(`已忽略消息：${message.type}`);
  }
}

async function createRemoteRoom() {
  if (!transferCryptoAvailable) {
    throw new Error(cryptoUnavailableMessage);
  }

  if (state.activeRoomCode || state.channelReady) {
    disconnectSignaling();
    resetSession();
  }

  state.signalUrl = normalizeSignalUrl(state.signalUrl);
  const client = await ensureSignalingClient();
  client.createRoom({ deviceName: state.deviceName });
}

async function joinRemoteRoom() {
  if (!transferCryptoAvailable) {
    throw new Error(cryptoUnavailableMessage);
  }

  const resolved = resolveRoomJoinInput(state.roomCode);
  if (!isValidRoomCode(resolved.roomId)) {
    throw new Error("请输入 6 位房间号、网页链接或有效邀请串");
  }

  if (!resolved.signalUrl) {
    throw new Error("邀请串中缺少可用的信令地址");
  }

  if (
    resolved.signalUrl !== normalizeSignalUrl(state.signalUrl) ||
    (state.activeRoomCode && state.activeRoomCode !== resolved.roomId)
  ) {
    disconnectSignaling();
    resetSession();
  }

  if (resolved.signalUrl !== normalizeSignalUrl(state.signalUrl)) {
    state.signalUrl = resolved.signalUrl;
    addLog(`已根据邀请链接切换信令地址：${resolved.signalUrl}`);
  } else {
    state.signalUrl = resolved.signalUrl;
  }

  if (resolved.inviteMode) {
    state.roomCode = resolved.roomId;
    addLog(`已解析邀请链接并提取房间号：${resolved.roomId}`);
  }

  const client = await ensureSignalingClient();
  client.joinRoom(resolved.roomId);
}

function leaveRoomAndDisconnect() {
  disconnectSignaling();
  resetSession();
  ElMessage.info("已断开连接");
}

function resetSignalUrlToDefault() {
  if (!state.defaultSignalUrl) {
    return;
  }

  state.signalUrl = state.defaultSignalUrl;
  ElMessage.success("已恢复默认信令地址");
}

async function copyActiveRoomCode() {
  if (!state.activeRoomCode) {
    throw new Error("当前还没有可复制的房间号");
  }

  await copyTextToClipboard(state.activeRoomCode, "已复制房间号", `已复制房间号：${state.activeRoomCode}`);
}

async function copyActiveRoomWebShareUrl() {
  if (!activeRoomWebShareUrl.value) {
    throw new Error("当前还没有可复制的网页直达链接");
  }

  await copyTextToClipboard(activeRoomWebShareUrl.value, "已复制网页链接");
}

async function copyActiveRoomInvite() {
  if (!activeRoomInvitePayload.value) {
    throw new Error("当前还没有可复制的邀请串");
  }

  await copyTextToClipboard(activeRoomInvitePayload.value, "已复制邀请串");
}

async function createRemoteOffer() {
  let attemptId = null;
  try {
    const nextSession = new WebRTCSession({
      iceServers: state.currentIceServers
    });
    bindSession(nextSession, "p2p");
    attemptId = beginConnectionAttempt("p2p", {
      message: "已有设备加入房间，正在生成 Offer 并等待直连数据通道..."
    });

    const offer = await nextSession.createOffer();
    signalingClient.sendOffer({ sdp: offer.sdp });
    updateConnectionAttempt(attemptId, {
      message: "Offer 已发送，正在等待对端 Answer 与直连数据通道建立..."
    });
    await nextSession.waitForChannelOpen(P2P_CHANNEL_OPEN_TIMEOUT_MS);
  } catch (error) {
    failConnectionAttemptIfActive(attemptId, "p2p", error.message);
    throw error;
  }
}

async function acceptRemoteOffer(payload) {
  let attemptId = null;
  try {
    const nextSession = new WebRTCSession({
      iceServers: state.currentIceServers
    });
    bindSession(nextSession, "p2p");
    attemptId = beginConnectionAttempt("p2p", {
      message: "已收到对端 Offer，正在创建 Answer 并协商直连数据通道..."
    });

    const answer = await nextSession.acceptOffer(payload);
    signalingClient.sendAnswer({ sdp: answer.sdp });
    updateConnectionAttempt(attemptId, {
      message: "Answer 已发送，正在等待直连数据通道打开..."
    });
    await nextSession.waitForChannelOpen(P2P_CHANNEL_OPEN_TIMEOUT_MS);
  } catch (error) {
    failConnectionAttemptIfActive(attemptId, "p2p", error.message);
    throw error;
  }
}

async function startLanReceiver() {
  const info = await desktopApi.startLanReceiver({
    deviceName: state.deviceName
  });

  applyLanReceiverState(info);
  addLog(`局域网接收器已就绪，监听端口 ${info.signalPort}`);
  state.nearbyPeers = await desktopApi.listLanPeers();
  state.lanLastRefreshedAt = Date.now();
  setConnectionFeedback({
    level: "info",
    title: "局域网接收器已开启",
    message: `本机正在监听局域网端口 ${info.signalPort}。`,
    hint: "局域网配对码和短时令牌会自动刷新；同 WiFi 下另一台客户端发现你后，可以直接点选建立局域网直连。"
  });
}

async function stopLanReceiver() {
  await desktopApi.stopLanReceiver();
  applyLanReceiverState();
  state.nearbyPeers = [];
  state.lanLastRefreshedAt = Date.now();
  addLog("局域网接收器已停止");
}

async function refreshLanPeers() {
  state.nearbyPeers = await desktopApi.listLanPeers();
  state.lanLastRefreshedAt = Date.now();
  addLog(`附近设备已刷新：${state.nearbyPeers.length} 台`);
}

function resolveLanConnectionFailure(peer, errorBody = {}) {
  switch (errorBody.error) {
    case "pairing_expired":
      return `${peer.deviceName} 的局域网配对口令刚刚过期，请等待其自动刷新后重试。`;
    case "invalid_pairing_token":
    case "invalid_pairing_code":
      return `${peer.deviceName} 的局域网配对信息已刷新，请从附近设备列表重新发起连接。`;
    case "receiver_busy":
      return `${peer.deviceName} 当前正在处理另一条局域网连接，请稍后再试。`;
    case "receiver_inactive":
      return `${peer.deviceName} 当前未开启局域网接收。`;
    default:
      return errorBody.message ?? "局域网直连失败";
  }
}

function resolveSignalingErrorMessage(payload = {}) {
  switch (payload.code) {
    case "client_already_in_room":
      return "当前客户端已经在另一个房间中，请先断开后再重试。";
    case "room_not_found":
      return "房间不存在，可能已经失效或被关闭。";
    case "room_full":
      return "当前房间已有两台设备，暂时无法再加入。";
    case "room_expired":
      return "房间已过期，请重新创建或获取新的房间号。";
    case "peer_not_connected":
      return "对端当前不在线，暂时无法继续信令协商。";
    default:
      return payload.message || "公网信令协商失败";
  }
}

async function connectLanPeer(peer) {
  let attemptId = null;
  try {
    if (!peer?.pairingToken || !peer?.pairingCode) {
      throw new Error("附近设备缺少局域网配对信息，请等待列表刷新后再试");
    }

    if (isLanPeerExpired(peer)) {
      throw new Error("附近设备的局域网配对信息已过期，请等待其自动刷新后再试");
    }

    const nextSession = new WebRTCSession({
      iceServers: [],
      lanOnly: true
    });
    bindSession(nextSession, "lan");
    attemptId = beginConnectionAttempt("lan", {
      message: `正在通过同 WiFi 局域网直连 ${peer.deviceName}...`
    });

    const offer = await nextSession.createOffer();
    const requestId = generateClientId();
    const controller = new AbortController();
    const timeoutId = setTimeout(() => controller.abort(), LAN_SIGNAL_TIMEOUT_MS);
    let response;

    try {
      const query = new URLSearchParams({
        token: peer.pairingToken,
        code: peer.pairingCode
      });
      response = await fetch(`http://${peer.address}:${peer.signalPort}/pair/offer?${query.toString()}`, {
        method: "POST",
        headers: {
          "Content-Type": "application/json"
        },
        signal: controller.signal,
        body: JSON.stringify({
          requestId,
          type: "offer",
          sdp: offer.sdp,
          fromPeerId: state.peerId,
          fromDeviceName: state.deviceName
        })
      });
    } catch (error) {
      if (error.name === "AbortError") {
        failConnectionAttemptIfActive(attemptId, "lan", "局域网对端在规定时间内没有响应本地握手请求。");
        throw new Error("同 WiFi 设备在规定时间内没有响应局域网握手请求");
      }

      throw error;
    } finally {
      clearTimeout(timeoutId);
    }

    if (!response.ok) {
      const errorBody = await response.json().catch(() => ({ message: "局域网直连失败" }));
      throw new Error(resolveLanConnectionFailure(peer, errorBody));
    }

    updateConnectionAttempt(attemptId, {
      message: `已收到 ${peer.deviceName} 的本地应答，正在等待直连数据通道打开...`
    });
    const answer = await response.json();
    await nextSession.acceptAnswer(answer);
    await nextSession.waitForChannelOpen(LAN_SIGNAL_TIMEOUT_MS);
    addLog(`${peer.deviceName} 已接受局域网直连请求`);
  } catch (error) {
    failConnectionAttemptIfActive(attemptId, "lan", error.message);
    throw error;
  }
}

async function handleIncomingLanOffer(request) {
  state.pendingLanRequest = request;
  addLog(`收到来自 ${request.offer.fromDeviceName || request.remoteAddress} 的局域网连接请求`);
  let attemptId = null;
  try {
    const nextSession = new WebRTCSession({
      iceServers: [],
      lanOnly: true
    });
    bindSession(nextSession, "lan");
    attemptId = beginConnectionAttempt("lan", {
      message: `收到来自 ${request.offer.fromDeviceName || request.remoteAddress} 的同 WiFi 连接请求。`
    });

    const answer = await nextSession.acceptOffer(request.offer);
    await desktopApi.respondToLanSignal({
      requestId: request.requestId,
      response: {
        type: "answer",
        sdp: answer.sdp
      }
    });

    updateConnectionAttempt(attemptId, {
      message: "局域网应答已返回，正在等待直连数据通道打开..."
    });
    await nextSession.waitForChannelOpen(LAN_SIGNAL_TIMEOUT_MS);
    addLog("局域网应答已返回给发起方");
  } catch (error) {
    failConnectionAttemptIfActive(attemptId, "lan", error.message);
    throw error;
  }
}

async function handlePeerPayload(payload, isActive) {
  if (payload instanceof ArrayBuffer) {
    await handleIncomingChunk(payload, isActive);
    return;
  }

  if (!payload || typeof payload !== "object") {
    addLog("已忽略非对象格式的对端消息");
    return;
  }

  switch (payload.kind) {
    case TRANSFER_CONTROL_KINDS.HELLO:
      addLog(`对端握手：${payload.deviceName}`);
      await handleSecureHello(payload, isActive);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_MANIFEST:
      await handleIncomingManifest(payload, isActive);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_RESUME_REQUEST:
      consumeResumeRequest(payload);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_RESUME_ACK:
      prepareIncomingTransferForResumeAck(payload);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_COMPLETE:
      await finalizeIncomingTransfer(payload, isActive);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_ERROR:
      addLog(`对端传输报错：${payload.message}`);
      markTransferFailed(payload.message);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_LIST_REQUEST:
      await handleIncomingFileListRequest(payload, isActive);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_LIST_RESPONSE:
      handleIncomingFileListResponse(payload);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_PULL_REQUEST:
      await handleIncomingFilePullRequest(payload, isActive);
      break;
    case TRANSFER_CONTROL_KINDS.FILE_PULL_RESPONSE:
      handleIncomingFilePullResponse(payload);
      break;
    default:
      addLog(`对端控制消息：${JSON.stringify(payload)}`);
  }
}

async function handleIncomingManifest(payload, isActive) {
  if (!state.secureChannelReady) {
    throw new Error("端到端加密握手尚未完成，已拒绝接收文件清单");
  }

  state.remotePullStatus = "";
  let resumeFromChunk = 0;
  let receivedBytes = 0;

  if (canResumeIncomingTransfer(state.incomingTransfer, payload)) {
    const summary = summarizeReceivedChunks(state.incomingTransfer.receivedChunks, state.incomingTransfer.size);
    resumeFromChunk = summary.resumeFromChunk;
    receivedBytes = summary.receivedBytes;
    state.incomingTransfer.id = payload.transferId;
    state.incomingTransfer.status = "negotiating";
    state.incomingTransfer.error = "";
    state.incomingTransfer.speedBps = 0;
    state.incomingTransfer.remainingSeconds = null;
    state.incomingTransfer.currentChunk = resumeFromChunk;
    state.incomingTransfer.totalChunks = payload.totalChunks;
    state.incomingTransfer.resumeFromChunk = resumeFromChunk;
    state.incomingTransfer.resumedBytes = receivedBytes;
    updateIncomingStatusDetail(`正在协商从 ${formatBytes(receivedBytes)} 处续传`);
    addLog(`可从 ${formatBytes(receivedBytes)} 处继续接收：${formatTransferPathLabel(payload)}`);
  } else {
    const persistedTransfer = await loadPersistedIncomingTransfer(payload).catch((error) => {
      addLog(`读取续传缓存失败：${error.message}`);
      return null;
    });
    if (!isActive()) return;

    state.incomingTransfer = createIncomingTransfer(payload);
    state.incomingTransfer.status = "negotiating";
    state.incomingTransfer.startedAt = Date.now();
    state.incomingTransfer.speedBps = 0;
    state.incomingTransfer.remainingSeconds = null;
    state.incomingTransfer.currentChunk = 0;
    state.incomingTransfer.totalChunks = payload.totalChunks;
    state.incomingTransfer.resumeFromChunk = 0;
    state.incomingTransfer.resumedBytes = 0;

    if (persistedTransfer) {
      resumeFromChunk = persistedTransfer.resumeFromChunk;
      receivedBytes = persistedTransfer.receivedBytes;
      state.incomingTransfer.receivedChunks = persistedTransfer.receivedChunks;
      state.incomingTransfer.receivedBytes = persistedTransfer.receivedBytes;
      state.incomingTransfer.currentChunk = persistedTransfer.resumeFromChunk;
      state.incomingTransfer.resumeFromChunk = persistedTransfer.resumeFromChunk;
      state.incomingTransfer.resumedBytes = persistedTransfer.receivedBytes;
      state.incomingTransfer.statusDetail = `已从上次会话恢复 ${formatBytes(persistedTransfer.receivedBytes)}`;
      addLog(`已为 ${formatTransferPathLabel(payload)} 恢复上次会话中的 ${formatBytes(persistedTransfer.receivedBytes)}`);
    } else {
      state.incomingTransfer.statusDetail = "正在协商传输起点";
      addLog(`收到文件：${formatTransferPathLabel(payload)}（${formatBytes(payload.size)}）`);
    }
  }

  session.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.FILE_RESUME_REQUEST,
    transferId: payload.transferId,
    name: payload.name,
    relativePath: payload.relativePath,
    size: payload.size,
    sha256: payload.sha256,
    resumeFromChunk,
    receivedBytes
  });
}

async function handleIncomingChunk(arrayBuffer, isActive) {
  if (!state.incomingTransfer || state.incomingTransfer.status !== "receiving") {
    addLog("收到二进制分片，但当前没有活跃接收任务");
    return;
  }

  if (!secureChannel || !state.secureChannelReady) {
    throw new Error("端到端加密通道未就绪，无法解密收到的文件分片");
  }

  const decryptedChunk = await secureChannel.decryptChunk(arrayBuffer, {
    transferId: state.incomingTransfer.id,
    expectedChunkIndex: state.incomingTransfer.receivedChunks.length + 1
  });
  if (!isActive()) return;

  state.incomingTransfer.receivedChunks.push(decryptedChunk.buffer);
  state.incomingTransfer.receivedBytes += decryptedChunk.buffer.byteLength;
  state.incomingTransfer.currentChunk = decryptedChunk.chunkIndex;
  updateIncomingStatusDetail(
    `正在接收分片 ${state.incomingTransfer.currentChunk} / ${
      state.incomingTransfer.totalChunks || state.incomingTransfer.currentChunk
    }`
  );
  updateTransferMetrics(state.incomingTransfer, state.incomingTransfer.receivedBytes);
  enqueueIncomingChunkPersistence(
    state.incomingTransfer,
    decryptedChunk.chunkIndex - 1,
    decryptedChunk.buffer
  );
}

async function finalizeIncomingTransfer(payload, isActive) {
  if (!state.incomingTransfer || state.incomingTransfer.id !== payload.transferId) {
    addLog("收到文件完成通知，但当前没有匹配的接收任务");
    return;
  }

  state.incomingTransfer.status = "verifying";
  updateIncomingStatusDetail("正在校验 SHA-256");
  const blob = new Blob(state.incomingTransfer.receivedChunks, {
    type: state.incomingTransfer.mimeType || "application/octet-stream"
  });
  const arrayBuffer = await blob.arrayBuffer();
  const digest = await digestArrayBuffer(arrayBuffer);
  if (!isActive()) return;

  if (blob.size !== state.incomingTransfer.size) {
    state.incomingTransfer.status = "failed";
    state.incomingTransfer.error = `文件大小不匹配：期望 ${state.incomingTransfer.size}，实际 ${blob.size}`;
    throw new Error(state.incomingTransfer.error);
  }

  if (digest !== state.incomingTransfer.sha256) {
    state.incomingTransfer.status = "failed";
    state.incomingTransfer.error = "SHA-256 校验失败";
    throw new Error(state.incomingTransfer.error);
  }

  await flushIncomingPersistQueue();
  if (!isActive()) return;
  await deletePersistedIncomingTransfer(state.incomingTransfer).catch((error) => {
    addLog(`删除续传缓存失败：${error.message}`);
  });
  if (!isActive()) return;

  let cachedLocally = false;
  if (canPersistReceivedFileLocally(state.incomingTransfer)) {
    cachedLocally = await persistReceivedFile(
      {
        id: state.incomingTransfer.id,
        name: state.incomingTransfer.name,
        relativePath: state.incomingTransfer.relativePath,
        size: state.incomingTransfer.size,
        mimeType: state.incomingTransfer.mimeType
      },
      arrayBuffer
    ).catch((error) => {
      addLog(`写入已接收文件缓存失败：${error.message}`);
      return false;
    });
    if (!isActive()) return;
  } else {
    addLog(
      `已接收 ${formatTransferPathLabel(state.incomingTransfer)}，但文件超过 ${formatBytes(
        RECEIVED_FILE_CACHE_MAX_BYTES
      )}，重启后只保留记录与已保存路径`
    );
  }

  const downloadUrl = URL.createObjectURL(blob);
  state.incomingTransfer.downloadUrl = downloadUrl;
  state.incomingTransfer.verified = true;
  state.incomingTransfer.status = "completed";
  updateIncomingStatusDetail("校验完成，可保存到本地");
  state.incomingTransfer.receivedChunks = [];
  state.incomingTransfer.remainingSeconds = 0;

  rememberTransfer(
    createTransferHistoryEntry({
      id: state.incomingTransfer.id,
      name: state.incomingTransfer.name,
      relativePath: state.incomingTransfer.relativePath,
      size: state.incomingTransfer.size,
      mimeType: state.incomingTransfer.mimeType,
      direction: "received",
      verified: true,
      sha256: digest,
      downloadUrl,
      cachedLocally
    })
  );
  addLog(`文件已接收并校验完成：${formatTransferPathLabel(state.incomingTransfer)}`);

  if (isWebMode && state.autoDownloadReceived) {
    triggerBrowserDownload(downloadUrl, state.incomingTransfer.name);
    addLog(`已自动触发浏览器下载：${formatTransferPathLabel(state.incomingTransfer)}`);
    ElMessage.success(`已接收 ${state.incomingTransfer.name}，正在下载`);
  }
}

async function chooseSharedDirectory() {
  if (typeof desktopApi.pickSharedDirectory !== "function") {
    throw new Error("当前运行环境不支持共享目录");
  }

  const result = await desktopApi.pickSharedDirectory();
  if (result?.canceled || !result?.directoryPath) {
    addLog("已取消选择共享目录");
    return;
  }

  state.sharedDirectoryRootPath = result.directoryPath;
  state.sharedDirectoryName = result.shareName || result.directoryPath.split(/[\\/]/).pop() || "shared";
  state.sharedDirectoryError = "";
  addLog(`已选择共享目录：${state.sharedDirectoryRootPath}`);
  ElMessage.success("共享目录已更新");
}

function clearSharedDirectory() {
  if (!state.sharedDirectoryRootPath) {
    return;
  }

  addLog(`已清空共享目录：${state.sharedDirectoryRootPath}`);
  state.sharedDirectoryRootPath = "";
  state.sharedDirectoryName = "";
  state.sharedDirectoryError = "";
}

async function requestRemoteDirectory(directoryPath = "") {
  if (!session || !state.channelReady) {
    throw new Error("数据通道尚未就绪");
  }

  if (!secureChannel || !state.secureChannelReady) {
    throw new Error("端到端加密握手尚未完成");
  }

  const normalizedDirectoryPath = normalizeDirectoryPath(directoryPath);
  pendingRemoteDirectoryRequestId = generateClientId();
  state.remoteDirectoryLoading = true;
  state.remoteDirectoryError = "";
  state.remotePullStatus = "";

  session.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.FILE_LIST_REQUEST,
    requestId: pendingRemoteDirectoryRequestId,
    directoryPath: normalizedDirectoryPath
  });
  addLog(`已请求远端目录：${normalizedDirectoryPath || "/"}`);
}

async function openRemoteDirectory(entry) {
  if (entry?.entryType !== "directory") {
    return;
  }

  await requestRemoteDirectory(entry.relativePath);
}

async function openRemoteDirectoryParent() {
  const normalizedDirectoryPath = normalizeDirectoryPath(state.remoteDirectoryPath);
  if (!normalizedDirectoryPath) {
    return;
  }

  const segments = normalizedDirectoryPath.split("/");
  segments.pop();
  await requestRemoteDirectory(segments.join("/"));
}

async function requestRemoteFile(entry) {
  if (!entry || entry.entryType !== "file") {
    return;
  }

  if (!session || !state.channelReady) {
    throw new Error("数据通道尚未就绪");
  }

  if (!secureChannel || !state.secureChannelReady) {
    throw new Error("端到端加密握手尚未完成");
  }

  pendingRemotePullRequestId = generateClientId();
  state.remotePullStatus = `已请求远端发送 ${entry.relativePath}`;
  session.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.FILE_PULL_REQUEST,
    requestId: pendingRemotePullRequestId,
    relativePath: normalizeTransferRelativePath(entry.relativePath, entry.name)
  });
  addLog(`已请求远端发送：${entry.relativePath}`);
}

async function respondWithRemoteDirectory(payload, response = {}) {
  session?.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.FILE_LIST_RESPONSE,
    requestId: payload.requestId,
    directoryPath: normalizeDirectoryPath(payload.directoryPath),
    shareName: response.shareName || "",
    entries: Array.isArray(response.entries) ? response.entries : [],
    error: response.error || ""
  });
}

async function handleIncomingFileListRequest(payload, isActive) {
  if (!payload?.requestId) {
    return;
  }

  if (!state.sharedDirectoryRootPath) {
    await respondWithRemoteDirectory(payload, {
      error: "对端当前还没有选择共享目录"
    });
    return;
  }

  if (typeof desktopApi.listSharedDirectory !== "function") {
    await respondWithRemoteDirectory(payload, {
      error: "当前运行环境不支持共享目录浏览"
    });
    return;
  }

  try {
    const result = await desktopApi.listSharedDirectory({
      rootPath: state.sharedDirectoryRootPath,
      directoryPath: payload.directoryPath
    });
    if (!isActive()) return;

    await respondWithRemoteDirectory(payload, {
      shareName: result?.shareName || state.sharedDirectoryName,
      entries: Array.isArray(result?.entries) ? result.entries : []
    });
    addLog(`已响应远端目录请求：${normalizeDirectoryPath(payload.directoryPath) || "/"}`);
  } catch (error) {
    if (!isActive()) return;
    await respondWithRemoteDirectory(payload, {
      error: error.message
    });
  }
}

function handleIncomingFileListResponse(payload) {
  if (pendingRemoteDirectoryRequestId && payload.requestId !== pendingRemoteDirectoryRequestId) {
    return;
  }

  pendingRemoteDirectoryRequestId = "";
  state.remoteDirectoryLoading = false;
  state.remoteDirectoryPath = normalizeDirectoryPath(payload.directoryPath);
  state.remoteDirectoryShareName = payload.shareName || "";
  state.remoteDirectoryEntries = Array.isArray(payload.entries) ? payload.entries : [];
  state.remoteDirectoryError = payload.error || "";
  state.remoteDirectoryLastUpdatedAt = Date.now();

  if (state.remoteDirectoryError) {
    addLog(`远端目录请求失败：${state.remoteDirectoryError}`);
    return;
  }

  addLog(
    `已收到远端目录 ${state.remoteDirectoryPath || "/"}，共 ${state.remoteDirectoryEntries.length} 个条目`
  );
}

function respondToFilePullRequest(payload, response = {}) {
  session?.sendJSON({
    kind: TRANSFER_CONTROL_KINDS.FILE_PULL_RESPONSE,
    requestId: payload.requestId,
    relativePath: normalizeTransferRelativePath(payload.relativePath, ""),
    accepted: Boolean(response.accepted),
    message: response.message || ""
  });
}

async function handleIncomingFilePullRequest(payload, isActive) {
  if (!payload?.requestId) {
    return;
  }

  if (!state.sharedDirectoryRootPath) {
    respondToFilePullRequest(payload, {
      accepted: false,
      message: "对端当前还没有选择共享目录"
    });
    return;
  }

  if (typeof desktopApi.resolveSharedFile !== "function") {
    respondToFilePullRequest(payload, {
      accepted: false,
      message: "当前运行环境不支持共享目录拉取"
    });
    return;
  }

  try {
    const descriptor = await desktopApi.resolveSharedFile({
      rootPath: state.sharedDirectoryRootPath,
      relativePath: payload.relativePath
    });
    if (!isActive()) return;
    const hadQueuedEntries = state.fileQueue.some((entry) => entry.status === "queued");
    const queueEntry = createQueueEntryFromSharedFileDescriptor(descriptor);
    state.fileQueue.push(queueEntry);
    syncPersistedOutgoingQueue();
    const queueBusy = Boolean(
      hadQueuedEntries ||
        (state.outgoingTransfer && ["hashing", "negotiating", "sending"].includes(state.outgoingTransfer.status))
    );

    respondToFilePullRequest(payload, {
      accepted: true,
      message: queueBusy
        ? `已加入发送队列，稍后开始传输 ${descriptor.relativePath}`
        : `正在准备发送 ${descriptor.relativePath}`
    });
    addLog(`对端请求拉取：${descriptor.relativePath}`);

    await processQueuedFiles().catch((error) => {
      addLog(`远端拉取文件已入队，但暂未开始发送：${error.message}`);
    });
  } catch (error) {
    if (!isActive()) return;
    respondToFilePullRequest(payload, {
      accepted: false,
      message: error.message
    });
  }
}

function handleIncomingFilePullResponse(payload) {
  if (pendingRemotePullRequestId && payload.requestId !== pendingRemotePullRequestId) {
    return;
  }

  pendingRemotePullRequestId = "";
  state.remotePullStatus = payload.accepted ? "已请求" : payload.message || "拉取失败";
  addLog(`远端拉取响应：${state.remotePullStatus}`);
}

function openFilePicker() {
  if (!canSendFile.value) {
    ElMessage.warning(
      state.channelReady ? "端到端加密握手尚未完成，请稍后再选择文件" : "请先连接对端，再选择要发送的文件"
    );
    return;
  }

  filePickerRef.value?.click();
}

function openFolderPicker() {
  if (!canSendFile.value) {
    ElMessage.warning(
      state.channelReady ? "端到端加密握手尚未完成，请稍后再选择文件夹" : "请先连接对端，再选择要发送的文件夹"
    );
    return;
  }

  folderPickerRef.value?.click();
}

function preventWindowFileDrop(event) {
  if (!isFileDragEvent(event)) {
    return;
  }

  event.preventDefault();

  if (event.type === "drop") {
    resetDropzoneState();
  }
}

function onDropzoneDragEnter(event) {
  if (!isFileDragEvent(event)) {
    return;
  }

  event.preventDefault();
  dropzoneDragDepth += 1;
  state.dropzoneActive = canSendFile.value;
}

function onDropzoneDragOver(event) {
  if (!isFileDragEvent(event)) {
    return;
  }

  event.preventDefault();
  event.dataTransfer.dropEffect = canSendFile.value ? "copy" : "none";
  state.dropzoneActive = canSendFile.value;
}

function onDropzoneDragLeave(event) {
  if (!isFileDragEvent(event)) {
    return;
  }

  event.preventDefault();

  dropzoneDragDepth = Math.max(0, dropzoneDragDepth - 1);
  if (dropzoneDragDepth === 0) {
    state.dropzoneActive = false;
  }
}

async function onDropzoneDrop(event) {
  if (!isFileDragEvent(event)) {
    return;
  }

  event.preventDefault();
  resetDropzoneState();

  if (!canSendFile.value) {
    ElMessage.warning(
      state.channelReady ? "端到端加密握手尚未完成，请稍后再拖拽文件" : "请先连接对端，再拖拽文件或文件夹"
    );
    return;
  }

  await runWithToast(async () => {
    const droppedFiles = await collectDroppedFiles(event.dataTransfer);
    if (droppedFiles.length === 0) {
      throw new Error("未从拖拽内容中识别到可发送的文件");
    }

    queueFiles(droppedFiles);
    addLog(`已通过拖拽加入 ${droppedFiles.length} 个文件到发送队列`);
    await processQueuedFiles();
  });
}

async function onFileSelected(event) {
  const files = Array.from(event.target.files ?? []);
  event.target.value = "";

  if (files.length === 0) {
    return;
  }

  queueFiles(files);
  await runWithToast(processQueuedFiles);
}

async function onFolderSelected(event) {
  const files = Array.from(event.target.files ?? []);
  event.target.value = "";

  if (files.length === 0) {
    return;
  }

  queueFiles(files);
  addLog(`已从文件夹选择中加入 ${files.length} 个文件`);
  await runWithToast(processQueuedFiles);
}

function queueFiles(files) {
  const entries = files.map(createQueuedFileEntry).filter(Boolean);
  if (entries.length === 0) {
    throw new Error("未识别到可发送的文件");
  }

  state.fileQueue.push(...entries);
  syncPersistedOutgoingQueue();
  addLog(`已加入 ${entries.length} 个文件到批量发送队列`);
}

async function processQueuedFiles() {
  if (!session || !state.channelReady) {
    throw new Error("数据通道尚未就绪");
  }

  if (!secureChannel || !state.secureChannelReady) {
    throw new Error("端到端加密握手尚未完成");
  }

  if (state.outgoingTransfer?.status === "failed") {
    throw new Error("请先重试或跳过当前失败文件，再继续发送队列中的其他文件");
  }

  if (state.outgoingTransfer && ["hashing", "negotiating", "sending"].includes(state.outgoingTransfer.status)) {
    return;
  }

  const nextEntry = state.fileQueue.find((entry) => entry.status === "queued");
  if (!nextEntry) {
    return;
  }

  await sendSelectedFile(nextEntry);
}

async function sendSelectedFile(queueEntry) {
  if (!session || !state.channelReady) {
    throw new Error("数据通道尚未就绪");
  }

  if (!secureChannel || !state.secureChannelReady) {
    throw new Error("端到端加密握手尚未完成");
  }

  const source = await resolveQueueEntrySource(queueEntry);
  const sourceMimeType = source.mimeType || queueEntry.mimeType || "application/octet-stream";
  const sourceSize = Number(source.size) || queueEntry.size;

  updateQueueEntry(queueEntry.id, {
    status: "sending",
    error: "",
    size: sourceSize,
    mimeType: sourceMimeType
  });

  state.outgoingTransfer = createOutgoingTransferState({
    name: queueEntry.name,
    relativePath: queueEntry.relativePath,
    size: sourceSize,
    mimeType: sourceMimeType,
    status: "hashing",
    statusDetail: "正在计算哈希并准备分片",
    sourceFile: source.file ?? null,
    sourcePath: queueEntry.sourcePath,
    queueEntryId: queueEntry.id
  });
  addLog(`正在准备文件：${formatTransferPathLabel(queueEntry)}`);

  try {
    const outgoing = await createOutgoingTransfer(source.file ?? { name: queueEntry.name }, {
      relativePath: queueEntry.relativePath,
      mimeType: sourceMimeType,
      size: sourceSize,
      buffer: source.buffer
    });

    state.outgoingTransfer = createOutgoingTransferState({
      id: outgoing.id,
      name: outgoing.name,
      relativePath: outgoing.relativePath,
      size: outgoing.size,
      mimeType: outgoing.mimeType,
      sha256: outgoing.sha256,
      status: "negotiating",
      statusDetail: "正在等待接收端返回续传状态，并准备 AES-GCM 分片加密",
      sourceFile: source.file ?? null,
      sourcePath: queueEntry.sourcePath,
      queueEntryId: queueEntry.id,
      totalChunks: outgoing.totalChunks
    });

    session.sendJSON({
      kind: TRANSFER_CONTROL_KINDS.FILE_MANIFEST,
      transferId: outgoing.id,
      name: outgoing.name,
      relativePath: outgoing.relativePath,
      size: outgoing.size,
      mimeType: outgoing.mimeType,
      chunkSize: outgoing.chunkSize,
      totalChunks: outgoing.totalChunks,
      sha256: outgoing.sha256
    });

    const resumeRequest = await waitForResumeRequest(outgoing);
    const resumeFromChunk = Math.min(
      outgoing.totalChunks,
      Math.max(0, Number(resumeRequest.resumeFromChunk) || 0)
    );
    const startOffset = Math.min(
      outgoing.buffer.byteLength,
      Math.max(0, Number(resumeRequest.receivedBytes) || resumeFromChunk * outgoing.chunkSize)
    );

    session.sendJSON(createResumeAckPayload(outgoing, resumeFromChunk, startOffset));

    state.outgoingTransfer.status = "sending";
    state.outgoingTransfer.sentBytes = startOffset;
    state.outgoingTransfer.startedAt = Date.now();
    state.outgoingTransfer.currentChunk = resumeFromChunk;
    state.outgoingTransfer.totalChunks = outgoing.totalChunks;
    state.outgoingTransfer.resumedBytes = startOffset;
    state.outgoingTransfer.resumeFromChunk = resumeFromChunk;

    if (startOffset > 0) {
      addLog(`继续发送 ${formatTransferPathLabel(outgoing)}，已复用 ${formatBytes(startOffset)}`);
      updateOutgoingStatusDetail(`从 ${formatBytes(startOffset)} 处继续发送`);
    } else {
      addLog(`从头开始发送 ${formatTransferPathLabel(outgoing)}`);
      updateOutgoingStatusDetail("从头开始发送");
    }

    let yieldedChunks = 0;

    for (let offset = startOffset; offset < outgoing.buffer.byteLength; offset += outgoing.chunkSize) {
      const end = Math.min(offset + outgoing.chunkSize, outgoing.buffer.byteLength);
      const chunkIndex = Math.floor(offset / outgoing.chunkSize) + 1;
      const encryptedChunk = await secureChannel.encryptChunk(outgoing.buffer.slice(offset, end), {
        transferId: outgoing.id,
        chunkIndex
      });
      session.sendBinary(encryptedChunk);
      state.outgoingTransfer.currentChunk = chunkIndex;
      state.outgoingTransfer.sentBytes = end;
      updateOutgoingStatusDetail(`正在发送分片 ${chunkIndex} / ${outgoing.totalChunks}`);
      updateTransferMetrics(state.outgoingTransfer, end);

      if (session.controlChannel?.bufferedAmount > TRANSFER_SEND_WINDOW_HIGH_WATERMARK) {
        updateOutgoingStatusDetail(
          `发送缓冲区已到 ${formatBytes(session.controlChannel.bufferedAmount)}，正在等待回落后继续`
        );
        await session.waitForBufferedAmountLow(TRANSFER_SEND_WINDOW_LOW_WATERMARK);
        updateOutgoingStatusDetail(`正在发送分片 ${chunkIndex} / ${outgoing.totalChunks}`);
      }

      yieldedChunks += 1;
      if (yieldedChunks >= TRANSFER_SEND_YIELD_CHUNK_INTERVAL) {
        yieldedChunks = 0;
        await yieldToMainThread();
      }
    }

    session.sendJSON({
      kind: TRANSFER_CONTROL_KINDS.FILE_COMPLETE,
      transferId: outgoing.id,
      size: outgoing.size,
      sha256: outgoing.sha256
    });

    state.outgoingTransfer.status = "completed";
    updateOutgoingStatusDetail("发送完成");
    state.outgoingTransfer.remainingSeconds = 0;
    updateQueueEntry(queueEntry.id, {
      status: "completed",
      error: ""
    });
    rememberTransfer(
      createTransferHistoryEntry({
        id: outgoing.id,
        name: outgoing.name,
        relativePath: outgoing.relativePath,
        size: outgoing.size,
        mimeType: outgoing.mimeType,
        direction: "sent",
        verified: true,
        sha256: outgoing.sha256
      })
    );
    addLog(`文件发送完成：${formatTransferPathLabel(outgoing)}`);
  } catch (error) {
    state.outgoingTransfer.status = "failed";
    state.outgoingTransfer.error = error.message;
    updateQueueEntry(queueEntry.id, {
      status: "failed",
      error: error.message
    });
    throw error;
  } finally {
    if (
      state.channelReady &&
      hasQueuedEntries() &&
      (!state.outgoingTransfer || state.outgoingTransfer.status !== "failed")
    ) {
      void runWithToast(processQueuedFiles);
    }
  }
}

async function retryFailedTransfer() {
  if (!state.outgoingTransfer?.sourceFile && !state.outgoingTransfer?.sourcePath) {
    throw new Error("当前没有可重试的失败文件");
  }

  addLog(`正在重试文件：${formatTransferPathLabel(state.outgoingTransfer)}`);
  const queueEntry = findQueueEntry(state.outgoingTransfer.queueEntryId);
  if (!queueEntry) {
    throw new Error("失败文件对应的队列项已不存在");
  }

  updateQueueEntry(queueEntry.id, {
    status: "queued",
    error: ""
  });
  state.outgoingTransfer = null;
  await processQueuedFiles();
}

function dismissFailedTransfer() {
  if (state.outgoingTransfer?.status !== "failed") {
    return;
  }

  const failedName = formatTransferPathLabel(state.outgoingTransfer);
  updateQueueEntry(state.outgoingTransfer.queueEntryId, {
    status: "skipped"
  });
  state.outgoingTransfer = null;
  addLog(`已跳过失败文件：${failedName}`);

  if (state.channelReady && hasQueuedEntries()) {
    void runWithToast(processQueuedFiles);
  }
}

function clearFinishedQueueEntries() {
  const before = state.fileQueue.length;
  state.fileQueue = state.fileQueue.filter((entry) => !["completed", "skipped"].includes(entry.status));
  syncPersistedOutgoingQueue();
  const removed = before - state.fileQueue.length;
  if (removed > 0) {
    addLog(`已清理 ${removed} 个已结束的队列项`);
  }
}

function triggerBrowserDownload(downloadUrl, fileName) {
  const anchor = document.createElement("a");
  anchor.href = downloadUrl;
  anchor.download = fileName;
  anchor.style.display = "none";
  document.body.appendChild(anchor);
  anchor.click();
  anchor.remove();
}

async function readTransferArrayBuffer(transfer) {
  if (!transfer) {
    throw new Error("当前没有可读取的已完成文件");
  }

  const downloadUrl = await ensureTransferDownloadUrl(transfer);
  const response = await fetch(downloadUrl);
  return response.arrayBuffer();
}

async function ensureTransferDownloadUrl(transfer) {
  if (!transfer) {
    throw new Error("当前没有可读取的已完成文件");
  }

  if (!transfer.downloadUrl) {
    if (transfer.direction !== "received" || !transfer.cachedLocally) {
      throw new Error("当前记录没有可恢复的本地文件缓存");
    }

    const cachedFile = await loadPersistedReceivedFile(transfer.id).catch((error) => {
      throw new Error(`恢复已接收文件缓存失败：${error.message}`);
    });

    if (!cachedFile?.buffer) {
      updateTransferHistoryEntry(transfer.id, {
        cachedLocally: false
      });
      throw new Error("当前记录对应的本地缓存已不存在，请使用已保存路径查看文件");
    }

    if (transfer.size > 0 && cachedFile.size > 0 && transfer.size !== cachedFile.size) {
      void deletePersistedReceivedFile(transfer.id).catch((error) => {
        addLog(`删除损坏的接收缓存失败：${error.message}`);
      });
      updateTransferHistoryEntry(transfer.id, {
        cachedLocally: false
      });
      throw new Error("当前记录对应的本地缓存大小异常，已停止继续导出");
    }

    transfer.downloadUrl = URL.createObjectURL(
      new Blob([cachedFile.buffer], {
        type: cachedFile.mimeType || transfer.mimeType || "application/octet-stream"
      })
    );
  }

  return transfer.downloadUrl;
}

async function saveTransferToDevice(transfer) {
  if (!transfer?.downloadUrl) {
    await ensureTransferDownloadUrl(transfer);
  }

  if (!canUseNativeSave.value) {
    triggerBrowserDownload(transfer.downloadUrl, transfer.name);
    addLog(`已触发浏览器下载：${formatTransferPathLabel(transfer)}`);
    return;
  }

  const arrayBuffer = await readTransferArrayBuffer(transfer);
  const result = await desktopApi.saveReceivedFile({
    name: transfer.name,
    relativePath: transfer.relativePath,
    mimeType: transfer.mimeType || "application/octet-stream",
    buffer: arrayBuffer
  });

  if (result?.canceled) {
    addLog(`已取消保存：${formatTransferPathLabel(transfer)}`);
    return;
  }

  if (!result?.filePath) {
    throw new Error(`保存 ${transfer.name} 失败`);
  }

  transfer.savedPath = result.filePath;
  if (transfer.id) {
    updateTransferHistoryEntry(transfer.id, {
      savedPath: result.filePath
    });
  }
  addLog(`文件已保存到：${result.filePath}`);
  ElMessage.success(`已保存 ${transfer.name}`);
}

async function exportReceivedHistoryToDirectory() {
  const transfers = [...receivedTransferHistoryEntries.value];
  if (transfers.length === 0) {
    throw new Error("当前没有可批量导出的已接收文件");
  }

  if (!canUseNativeBatchSave.value) {
    for (const transfer of transfers) {
      const downloadUrl = await ensureTransferDownloadUrl(transfer);
      triggerBrowserDownload(downloadUrl, transfer.name);
    }
    addLog(`已触发 ${transfers.length} 个已接收文件的浏览器下载`);
    ElMessage.success(`已触发 ${transfers.length} 个文件下载`);
    return;
  }

  const directoryResult = await desktopApi.pickReceivedDirectory({
    suggestedName: "p2p-received"
  });

  if (directoryResult?.canceled || !directoryResult?.directoryPath) {
    addLog("已取消批量导出");
    return;
  }

  let savedCount = 0;
  let failedCount = 0;

  for (const transfer of transfers) {
    try {
      const buffer = await readTransferArrayBuffer(transfer);
      const result = await desktopApi.saveReceivedFileToDirectory({
        directoryPath: directoryResult.directoryPath,
        name: transfer.name,
        relativePath: transfer.relativePath,
        mimeType: transfer.mimeType || "application/octet-stream",
        buffer
      });

      if (!result?.filePath) {
        throw new Error("未返回保存路径");
      }

      transfer.savedPath = result.filePath;
      updateTransferHistoryEntry(transfer.id, {
        savedPath: result.filePath
      });
      savedCount += 1;
    } catch (error) {
      failedCount += 1;
      addLog(`批量导出失败：${formatTransferPathLabel(transfer)}，原因：${error.message}`);
    }
  }

  if (savedCount > 0) {
    addLog(`已批量导出 ${savedCount} 个文件到：${directoryResult.directoryPath}`);
  }

  if (failedCount > 0) {
    ElMessage.warning(`批量导出完成，成功 ${savedCount} 个，失败 ${failedCount} 个`);
    return;
  }

  ElMessage.success(`已导出 ${savedCount} 个文件`);
}

function disconnectSignaling() {
  if (signalingClient) {
    signalingClient.disconnect();
    signalingClient = null;
  }
  state.signalingConnected = false;
  clearActiveRemoteRoom();
  resetRemoteDirectoryBrowser();
  setConnectionFeedback({
    level: "neutral",
    title: "已断开信令",
    message: "当前信令连接已经断开。",
    hint: "你仍然可以继续局域网路径，或重新连接信令后走公网 P2P 直连。"
  });
}

function runWithToast(action) {
  return Promise.resolve()
    .then(() => action())
    .catch((error) => {
      addLog(error.message);
      ElMessage.error(error.message);
    });
}

onMounted(async () => {
  const config = await desktopApi.getConfig();
  state.appName = config.appName;
  state.peerId = config.peerId;
  state.deviceName = `${config.appName} ${isWebMode ? "Web" : navigator.platform}`;
  state.defaultSignalUrl = config.defaultSignalUrl;
  state.signalUrl = config.defaultSignalUrl;
  state.currentIceServers = config.defaultStunUrls.map((url) => ({ urls: [url] }));
  applyLanReceiverState(await desktopApi.getLanReceiverState().catch(() => ({})));
  void refreshQrScannerSupport();

  window.addEventListener("dragover", preventWindowFileDrop);
  window.addEventListener("drop", preventWindowFileDrop);

  void pruneStalePersistedTransfers()
    .then((removedCount) => {
      if (removedCount > 0) {
        addLog(`已清理 ${removedCount} 条过期续传缓存记录`);
      }
    })
    .catch((error) => {
      addLog(`清理过期续传缓存失败：${error.message}`);
    });

  void restorePersistedOutgoingQueue()
    .then((restoredCount) => {
      if (restoredCount > 0) {
        addLog(`已恢复 ${restoredCount} 个上次未完成的发送队列项`);
      }
    })
    .catch((error) => {
      addLog(`恢复发送队列失败：${error.message}`);
    });

  const restoredHistoryCount = restorePersistedTransferHistory();
  if (restoredHistoryCount > 0) {
    addLog(`已恢复 ${restoredHistoryCount} 条本地传输记录`);
  }

  void prunePersistedReceivedFiles(
    state.transferHistory.filter((entry) => entry.direction === "received" && entry.cachedLocally).map((entry) => entry.id)
  )
    .then((removedCount) => {
      if (removedCount > 0) {
        addLog(`已清理 ${removedCount} 条孤立的已接收文件缓存`);
      }
    })
    .catch((error) => {
      addLog(`清理已接收文件缓存失败：${error.message}`);
    });

  removePeersListener = desktopApi.onLanPeers((peers) => {
    state.nearbyPeers = peers;
    state.lanLastRefreshedAt = Date.now();
  });

  removeSignalListener = desktopApi.onLanSignalRequest((request) => {
    void handleIncomingLanOffer(request).catch((error) => {
      addLog(`处理局域网请求失败：${error.message}`);
      ElMessage.error(error.message);
    });
  });

  removeReceiverStateListener = desktopApi.onLanReceiverState((receiverState) => {
    const previousCode = state.pairingCode;
    const wasActive = state.lanReceiverActive;
    applyLanReceiverState(receiverState);

    if (state.lanReceiverActive && previousCode !== state.pairingCode) {
      if (wasActive) {
        addLog(`局域网配对码已自动刷新：${state.pairingCode}`);
      }
      state.lanLastRefreshedAt = Date.now();
    }
  });

  const urlJoinParams = extractRoomJoinParamsFromLocation();
  if (urlJoinParams.roomId) {
    if (urlJoinParams.signalUrl) {
      state.signalUrl = urlJoinParams.signalUrl;
    }
    state.roomCode = urlJoinParams.roomId;
    addLog(`从页面链接检测到房间号 ${urlJoinParams.roomId}，正在自动加入`);

    if (typeof window !== "undefined" && typeof window.history?.replaceState === "function") {
      const cleanedUrl = new URL(window.location.href);
      cleanedUrl.searchParams.delete("room");
      cleanedUrl.searchParams.delete("signal");
      window.history.replaceState({}, "", cleanedUrl.toString());
    }

    if (transferCryptoAvailable) {
      void runWithToast(joinRemoteRoom);
    }
  }
});

onBeforeUnmount(() => {
  syncPersistedOutgoingQueue();
  persistTransferHistoryEntries(state.transferHistory);
  removePeersListener();
  removeSignalListener();
  removeReceiverStateListener();
  window.removeEventListener("dragover", preventWindowFileDrop);
  window.removeEventListener("drop", preventWindowFileDrop);
  disconnectSignaling();
  stopQrScanner();
  resetSession();
  resetDropzoneState();
  revokeTransferUrls();
});
</script>

<template>
  <div class="app-shell" :class="{ 'is-web-mode': isWebMode }">
    <input ref="filePickerRef" class="hidden-input" type="file" multiple @change="onFileSelected" />
    <input
      ref="folderPickerRef"
      class="hidden-input"
      type="file"
      multiple
      webkitdirectory
      directory
      @change="onFolderSelected"
    />
    <input
      ref="scanImagePickerRef"
      class="hidden-input"
      type="file"
      accept="image/*"
      @change="onQrImageSelected"
    />

    <header class="hero">
      <div class="hero-brand">
        <img class="brand-logo" :src="brandLogoUrl" alt="墨盒熊" width="60" height="60" />
        <div>
          <h1>{{ state.appName }}</h1>
          <small v-if="isPlainHttp" class="http-notice">{{ httpNotice }}</small>
        </div>
      </div>
      <div class="status-strip">
        <span class="status-pill" role="status" :data-tone="connectionSummary.tone">
          {{ connectionSummary.label }}
        </span>
        <el-button plain :aria-expanded="state.showAdvanced" @click="state.showAdvanced = !state.showAdvanced">
          {{ state.showAdvanced ? "收起" : "设置与诊断" }}
        </el-button>
        <a
          v-if="isWebMode"
          class="release-link"
          href="https://github.com/wyl1924/p2p-nas-transfer/releases"
          target="_blank"
          rel="noopener noreferrer"
        >下载中心</a>
      </div>
    </header>

    <section v-if="!transferCryptoAvailable" class="connection-banner" data-level="error" role="alert">
      {{ cryptoUnavailableMessage }}
    </section>
    <section
      v-else-if="['warning', 'error'].includes(state.connectionFeedback.level)"
      class="connection-banner"
      :data-level="state.connectionFeedback.level"
      role="alert"
    >
      <strong>{{ state.connectionFeedback.title }}</strong>
      <p v-if="state.connectionFeedback.level === 'error'">{{ state.connectionFeedback.message }}</p>
      <small v-if="state.showAdvanced">{{ state.connectionFeedback.hint }}</small>
    </section>

    <section v-if="state.showAdvanced" class="panel diagnostics-panel">
      <div class="panel-header">
        <h2>连接诊断</h2>
        <span class="meta">最后刷新：{{ connectionDiagnosticsLastUpdatedLabel }}</span>
      </div>
      <div class="action-row">
        <el-button plain :disabled="!canRefreshConnectionDiagnostics" @click="runWithToast(refreshConnectionDiagnostics)">
          {{ state.connectionDiagnostics.refreshing ? "刷新中..." : "刷新诊断" }}
        </el-button>
        <el-button plain :disabled="!canCopyConnectionDiagnostics" @click="runWithToast(copyConnectionDiagnostics)">
          复制诊断摘要
        </el-button>
      </div>
      <div class="diagnostic-advisor" :data-level="connectionAdvisor.level">
        <div class="transfer-header">
          <strong>{{ connectionAdvisor.title }}</strong>
          <span class="tag-badge">{{ localizeAdvisorLevel(connectionAdvisor.level) }}</span>
        </div>
        <p class="diagnostic-note">{{ connectionAdvisor.summary }}</p>
        <ul v-if="connectionAdvisor.recommendations.length" class="advice-list">
          <li v-for="recommendation in connectionAdvisor.recommendations" :key="recommendation">{{ recommendation }}</li>
        </ul>
      </div>
      <div class="diagnostics-grid">
        <div class="diagnostic-item">
          <span>诊断路径</span>
          <strong>{{ connectionDiagnosticsRouteLabel }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>候选对状态</span>
          <strong>{{ state.connectionDiagnostics.candidatePairState || "--" }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>本地候选</span>
          <strong>{{ localizeCandidateType(state.connectionDiagnostics.localCandidateType) }}</strong>
          <small>{{ state.connectionDiagnostics.localCandidateAddress || "--" }}</small>
        </div>
        <div class="diagnostic-item">
          <span>本地已收集候选</span>
          <strong>{{ observedLocalCandidateTypesLabel }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>远端候选</span>
          <strong>{{ localizeCandidateType(state.connectionDiagnostics.remoteCandidateType) }}</strong>
          <small>{{ state.connectionDiagnostics.remoteCandidateAddress || "--" }}</small>
        </div>
        <div class="diagnostic-item">
          <span>远端已收集候选</span>
          <strong>{{ observedRemoteCandidateTypesLabel }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>传输协议</span>
          <strong>{{ state.connectionDiagnostics.transportProtocol || "--" }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>往返时延</span>
          <strong>{{ formatLatency(state.connectionDiagnostics.currentRoundTripTimeMs) }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>已发送 / 已接收</span>
          <strong>{{ formatBytes(state.connectionDiagnostics.bytesSent) }} / {{ formatBytes(state.connectionDiagnostics.bytesReceived) }}</strong>
        </div>
        <div class="diagnostic-item">
          <span>数据通道缓冲区</span>
          <strong>{{ formatBytes(state.connectionDiagnostics.channelBufferedAmount) }}</strong>
        </div>
      </div>
      <p class="diagnostic-note">
        ICE Server {{ state.currentIceServers.length }} 个，当前房间 {{ state.activeRoomCode || "未加入" }}，信令
        {{ state.signalingConnected ? "已连接" : "未连接" }}。
      </p>
    </section>

    <section class="grid workspace-grid">
      <article class="panel pairing-panel">
        <div class="panel-header">
          <h2>{{ isWebMode ? "房间配对" : "公网 P2P" }}</h2>
        </div>
        <div v-if="!state.activeRoomCode && !canSendFile" class="panel-note">
          <p>电脑、手机、平板，任选两台即可互传。</p>
          <p>一端创建房间，另一端用 6 位房间号{{ isWebMode ? "或链接" : "" }}加入。</p>
        </div>

        <template v-if="!isWebMode">
          <label class="field">
            <span>信令地址</span>
            <el-input v-model="state.signalUrl" placeholder="ws://127.0.0.1:8080/ws" />
          </label>
        </template>

        <div class="action-row">
          <el-button
            v-if="!canSendFile"
            type="primary"
            :disabled="!canCreateRoom"
            @click="runWithToast(createRemoteRoom)"
          >{{ state.activeRoomCode ? "重新创建" : "创建房间" }}</el-button>
          <el-button v-if="state.activeRoomCode || state.signalingConnected || state.channelReady" @click="leaveRoomAndDisconnect">
            {{ state.activeRoomCode ? "离开房间" : "断开连接" }}
          </el-button>
          <template v-if="!isWebMode && state.showAdvanced">
            <el-button plain :disabled="!canProbeSignalServer" :loading="state.signalProbe.checking" @click="runWithToast(runSignalProbe)">
              检查信令
            </el-button>
            <el-button :disabled="!state.signalingConnected" @click="signalingClient?.sendPing()">心跳</el-button>
            <el-button @click="disconnectSignaling">断开信令</el-button>
          </template>
        </div>

        <div v-if="state.activeRoomCode" class="room-invite-card">
          <div class="transfer-header">
            <p class="invite-code">{{ state.activeRoomCode }}</p>
            <span v-if="!canSendFile" class="meta">{{ activeRoomExpired ? "已过期" : activeRoomExpiryLabel + " 到期" }}</span>
          </div>
          <template v-if="!canSendFile">
            <div v-if="isWebMode && activeRoomWebShareUrl" class="qr-mode-switch">
              <button
                type="button"
                class="qr-mode-button"
                :data-active="state.webQrMode === 'web'"
                @click="state.webQrMode = 'web'"
              >网页扫码</button>
              <button
                type="button"
                class="qr-mode-button"
                :data-active="state.webQrMode === 'app'"
                @click="state.webQrMode = 'app'"
              >客户端扫码</button>
            </div>
            <div v-if="activeRoomQrPreview.svg" class="invite-qr-preview" v-html="activeRoomQrPreview.svg" />
            <p v-else class="error-text">{{ activeRoomQrPreview.error || "二维码暂不可用" }}</p>
            <div class="action-row">
              <el-button v-if="isWebMode && activeRoomWebShareUrl" type="primary" plain @click="runWithToast(copyActiveRoomWebShareUrl)">
                复制链接
              </el-button>
              <el-button plain @click="runWithToast(copyActiveRoomCode)">复制房间号</el-button>
              <el-button plain :disabled="!activeRoomInvitePayload" @click="runWithToast(copyActiveRoomInvite)">
                复制邀请串
              </el-button>
            </div>
          </template>
        </div>

        <div v-if="!canSendFile" class="join-room-field">
          <el-input
            v-model="state.roomCode"
            aria-label="房间号或邀请链接"
            placeholder="6 位房间号或邀请链接"
            @keyup.enter="runWithToast(joinRemoteRoom)"
          />
          <el-button
            type="primary"
            :disabled="!canJoinRoom"
            @click="runWithToast(joinRemoteRoom)"
          >加入房间</el-button>
        </div>

        <div v-if="qrPairingState.active || (qrPairingState.supported && !canSendFile)" class="scanner-controls">
          <div class="action-row">
            <el-button v-if="qrPairingState.active" @click="stopQrScanner">关闭扫码</el-button>
            <el-button v-else-if="cameraAvailable" plain :loading="qrPairingState.starting" @click="runWithToast(startQrScanner)">
              摄像头扫码
            </el-button>
            <el-button plain :loading="qrPairingState.scanningImage" @click="runWithToast(triggerQrImagePicker)">
              识别二维码图片
            </el-button>
          </div>
          <p v-if="qrPairingState.error" class="error-text">{{ qrPairingState.error }}</p>
          <div v-if="qrPairingState.active" class="qr-scanner-stage">
            <video ref="scannerVideoRef" class="qr-scanner-video" autoplay muted playsinline />
            <div class="qr-scanner-overlay">对准二维码</div>
          </div>
        </div>

        <div v-if="!isWebMode && state.showAdvanced" class="room-invite-card">
          <div class="transfer-header">
            <strong>信令服务检查</strong>
            <span class="tag-badge">{{ state.signalProbe.reachable ? "可达" : state.signalProbe.checkedAt ? "异常" : "未检查" }}</span>
          </div>
          <div class="transfer-meta">
            <span>最后检查</span>
            <span>{{ signalProbeCheckedLabel }}</span>
          </div>
          <p class="path-text">目标地址：{{ state.signalProbe.checkedSignalUrl || normalizeSignalUrl(state.signalUrl) || "--" }}</p>
          <div class="transfer-meta">
            <span>/health</span>
            <span>
              {{
                state.signalProbe.health.ok
                  ? `${state.signalProbe.health.statusText || "ok"} (${state.signalProbe.health.status})`
                  : state.signalProbe.health.error || "--"
              }}
            </span>
          </div>
          <div class="transfer-meta">
            <span>/version</span>
            <span>
              {{
                state.signalProbe.version.ok
                  ? state.signalProbe.version.version || "unknown"
                  : state.signalProbe.version.error || "--"
              }}
            </span>
          </div>
          <p class="path-text">
            {{
              state.signalProbe.iceConfig.ok
                ? `ICE：${state.signalProbe.iceConfig.stunUrls.join(", ") || "未返回 ICE 地址"}`
                : `ICE 配置：${state.signalProbe.iceConfig.error || "--"}`
            }}
          </p>
          <div class="action-row">
            <el-button plain :disabled="!canCopySignalProbeSummary" @click="runWithToast(copySignalProbeSummary)">
              复制检查结果
            </el-button>
          </div>
        </div>
      </article>

      <article v-if="!isWebMode" class="panel">
        <div class="panel-header">
          <h2>局域网直连</h2>
          <span v-if="state.showAdvanced" class="meta">最近刷新 {{ formatTimestamp(state.lanLastRefreshedAt) }}</span>
        </div>
        <label class="field">
          <span>设备名称</span>
          <el-input v-model="state.deviceName" />
        </label>
        <div class="row">
          <el-button type="primary" @click="runWithToast(startLanReceiver)" :disabled="state.lanReceiverActive">
            开启接收
          </el-button>
          <el-button @click="runWithToast(stopLanReceiver)" :disabled="!state.lanReceiverActive">
            停止接收
          </el-button>
          <el-button @click="runWithToast(refreshLanPeers)">刷新</el-button>
        </div>
        <div v-if="state.lanReceiverActive" class="receiver-card">
          <span>配对码</span>
          <strong>{{ state.pairingCode }}</strong>
          <small v-if="state.signalPort">端口 {{ state.signalPort }}</small>
          <small v-if="state.lanReceiverActive">
            {{ lanReceiverExpired ? "配对口令正在刷新" : `有效期至 ${lanReceiverExpiryLabel}` }}
          </small>
        </div>
        <div class="peer-list">
          <button
            v-for="peer in state.nearbyPeers"
            :key="peer.peerId"
            class="peer-card"
            :disabled="isLanPeerExpired(peer)"
            @click="runWithToast(() => connectLanPeer(peer))"
          >
            <strong>{{ peer.deviceName }}</strong>
            <span>{{ peer.address }}:{{ peer.signalPort }}</span>
            <small>配对码 {{ peer.pairingCode }}</small>
            <small>
              {{ isLanPeerExpired(peer) ? "配对信息已过期" : `有效期至 ${formatTimestamp(peer.expiresAt)}` }}
            </small>
          </button>
          <p v-if="state.lanReceiverActive && !state.nearbyPeers.length" class="empty">未发现附近设备</p>
        </div>
      </article>

      <article class="panel transfer-panel">
        <div class="panel-header">
          <h2>文件传输</h2>
          <label v-if="isWebMode" class="auto-download-toggle">
            <input v-model="state.autoDownloadReceived" type="checkbox" />
            <span>自动下载</span>
          </label>
        </div>
        <div v-if="transferCryptoAvailable" class="panel-note transfer-security">
          <p class="encryption-label">
            <strong>
              <svg aria-hidden="true" width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 2 3 6v5c0 5 3.6 8.7 9 11 5.4-2.3 9-6 9-11V6z" />
                <path d="m8 12 2.7 2.7L16 9" />
              </svg>
              文件端到端加密
            </strong>
            <span>ECDH + AES-256-GCM</span>
          </p>
          <p class="file-privacy">{{ filePrivacyNotice }}</p>
        </div>
        <div class="row">
          <el-button type="primary" :disabled="!canSendFile" @click="openFilePicker">
            选择文件
          </el-button>
          <el-button :disabled="!canSendFile" @click="openFolderPicker">
            选择文件夹
          </el-button>
          <el-button
            v-if="isWebMode && canSendFile"
            plain
            @click="state.showWebRemoteShare = !state.showWebRemoteShare"
          >
            {{ state.showWebRemoteShare ? "收起对端共享目录" : "浏览对端共享目录" }}
          </el-button>
        </div>
        <div
          class="dropzone"
          :class="{ 'is-clickable': canSendFile }"
          :data-active="state.dropzoneActive"
          :data-disabled="!canSendFile"
          @click="canSendFile && openFilePicker()"
          @dragenter="onDropzoneDragEnter"
          @dragover="onDropzoneDragOver"
          @dragleave="onDropzoneDragLeave"
          @drop="onDropzoneDrop"
        >
          <svg width="28" height="28" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 16V3m-5 5 5-5 5 5M4 14v5a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-5" />
          </svg>
          <strong>{{ dropzoneTitle }}</strong>
        </div>

        <div v-if="state.fileQueue.length > 1 || (state.fileQueue.length && !state.outgoingTransfer)" class="queue-card">
          <div class="transfer-header">
            <strong>批量队列</strong>
            <span class="tag-badge">{{ state.fileQueue.length }}</span>
          </div>
          <div class="action-row">
            <el-button plain :disabled="!canClearFinishedQueueEntries" @click="clearFinishedQueueEntries">
              清理已完成
            </el-button>
          </div>
          <div class="queue-summary">
            <span v-if="fileQueueSummary.queued">排队中 {{ fileQueueSummary.queued }}</span>
            <span v-if="fileQueueSummary.sending">发送中 {{ fileQueueSummary.sending }}</span>
            <span v-if="fileQueueSummary.completed">已完成 {{ fileQueueSummary.completed }}</span>
            <span v-if="fileQueueSummary.failed">失败 {{ fileQueueSummary.failed }}</span>
            <span v-if="fileQueueSummary.skipped">已跳过 {{ fileQueueSummary.skipped }}</span>
          </div>
          <ul class="queue-list">
            <li v-for="entry in state.fileQueue" :key="entry.id">
              <div class="queue-item-main">
                <span>{{ entry.name }}</span>
                <small v-if="hasExtraRelativePath(entry)" class="path-text">{{ entry.relativePath }}</small>
                <small>{{ formatBytes(entry.size) }}</small>
              </div>
              <div class="queue-item-side">
                <span class="queue-status" :data-status="entry.status">{{ localizeTransferStatus(entry.status) }}</span>
                <small v-if="entry.error" class="queue-error">{{ entry.error }}</small>
              </div>
            </li>
          </ul>
        </div>

        <div v-if="state.outgoingTransfer" class="transfer-card">
          <div class="transfer-header">
            <strong>发送 · {{ state.outgoingTransfer.name }}</strong>
            <span class="tag-badge">{{ localizeTransferStatus(state.outgoingTransfer.status) }}</span>
          </div>
          <p v-if="hasExtraRelativePath(state.outgoingTransfer)" class="path-text">
            {{ state.outgoingTransfer.relativePath }}
          </p>
          <p v-if="state.showAdvanced && state.outgoingTransfer.statusDetail" class="transfer-detail">{{ state.outgoingTransfer.statusDetail }}</p>
          <div class="transfer-meta">
            <span>{{ formatBytes(state.outgoingTransfer.sentBytes) }} / {{ formatBytes(state.outgoingTransfer.size) }}</span>
          </div>
          <div v-if="state.showAdvanced" class="transfer-meta">
            <span>分片 {{ state.outgoingTransfer.currentChunk || 0 }} / {{ state.outgoingTransfer.totalChunks || 0 }}</span>
            <span v-if="state.outgoingTransfer.resumedBytes > 0">
              已续传 {{ formatBytes(state.outgoingTransfer.resumedBytes) }}
            </span>
          </div>
          <div v-if="state.outgoingTransfer.status === 'sending'" class="transfer-meta">
            <span>{{ formatSpeed(state.outgoingTransfer.speedBps) }}</span>
            <span>预计剩余 {{ formatDuration(state.outgoingTransfer.remainingSeconds) }}</span>
          </div>
          <el-progress :percentage="outgoingProgress" :status="state.outgoingTransfer.status === 'failed' ? 'exception' : ''" />
          <div v-if="state.outgoingTransfer.status === 'failed'" class="action-row">
            <el-button type="primary" plain :disabled="!canRetryFailedTransfer" @click="runWithToast(retryFailedTransfer)">
              重试失败文件
            </el-button>
            <el-button @click="dismissFailedTransfer">跳过失败文件</el-button>
          </div>
          <p v-if="state.outgoingTransfer.error" class="error-text">{{ state.outgoingTransfer.error }}</p>
        </div>

        <div v-if="state.incomingTransfer" class="transfer-card">
          <div class="transfer-header">
            <strong>接收 · {{ state.incomingTransfer.name }}</strong>
            <span class="tag-badge">{{ localizeTransferStatus(state.incomingTransfer.status) }}</span>
          </div>
          <p v-if="hasExtraRelativePath(state.incomingTransfer)" class="path-text">
            {{ state.incomingTransfer.relativePath }}
          </p>
          <p v-if="state.showAdvanced && state.incomingTransfer.statusDetail" class="transfer-detail">{{ state.incomingTransfer.statusDetail }}</p>
          <div class="transfer-meta">
            <span>{{ formatBytes(state.incomingTransfer.receivedBytes) }} / {{ formatBytes(state.incomingTransfer.size) }}</span>
          </div>
          <div v-if="state.showAdvanced" class="transfer-meta">
            <span>分片 {{ state.incomingTransfer.currentChunk || 0 }} / {{ state.incomingTransfer.totalChunks || 0 }}</span>
            <span v-if="state.incomingTransfer.resumedBytes > 0">
              已续传 {{ formatBytes(state.incomingTransfer.resumedBytes) }}
            </span>
          </div>
          <div v-if="state.incomingTransfer.status === 'receiving'" class="transfer-meta">
            <span>{{ formatSpeed(state.incomingTransfer.speedBps) }}</span>
            <span>预计剩余 {{ formatDuration(state.incomingTransfer.remainingSeconds) }}</span>
          </div>
          <el-progress :percentage="incomingProgress" :status="state.incomingTransfer.status === 'failed' ? 'exception' : ''" />
          <div v-if="state.incomingTransfer.downloadUrl" class="action-row">
            <el-button type="primary" plain @click="runWithToast(() => saveTransferToDevice(state.incomingTransfer))">
              {{ isWebMode ? "下载文件" : "保存到本机" }}
            </el-button>
          </div>
          <p v-if="state.incomingTransfer.error" class="error-text">{{ state.incomingTransfer.error }}</p>
        </div>
      </article>

      <article v-if="!isWebMode || (canSendFile && state.showWebRemoteShare)" class="panel remote-nas-panel">
        <div class="panel-header">
          <h2>{{ isWebMode ? "对端共享目录" : "轻量 NAS" }}</h2>
        </div>

        <div v-if="!isWebMode" class="transfer-card">
          <div class="action-row">
            <el-button type="primary" plain :disabled="!canChooseSharedDirectory" @click="runWithToast(chooseSharedDirectory)">
              选择共享目录
            </el-button>
            <el-button plain :disabled="!state.sharedDirectoryRootPath" @click="clearSharedDirectory">
              清空共享目录
            </el-button>
          </div>
          <p v-if="state.sharedDirectoryRootPath" class="path-text">正在共享 {{ state.sharedDirectoryRootPath }}</p>
        </div>

        <div class="transfer-card">
          <div class="transfer-header">
            <strong>远端目录浏览</strong>
            <span class="tag-badge">{{ state.remoteDirectoryShareName || "未刷新" }}</span>
          </div>
          <div class="action-row">
            <el-button type="primary" :disabled="!canBrowseRemoteDirectory" @click="runWithToast(() => requestRemoteDirectory(state.remoteDirectoryPath))">
              {{ state.remoteDirectoryLoading ? "刷新中..." : "浏览远端共享" }}
            </el-button>
            <el-button plain :disabled="!state.remoteDirectoryPath || state.remoteDirectoryLoading" @click="runWithToast(openRemoteDirectoryParent)">
              返回上级
            </el-button>
          </div>
          <div v-if="state.remoteDirectoryPath" class="breadcrumb-row">
            <button
              v-for="crumb in remoteDirectoryBreadcrumbs"
              :key="crumb.path || 'root'"
              class="breadcrumb-button"
              type="button"
              :disabled="state.remoteDirectoryLoading && crumb.path === state.remoteDirectoryPath"
              @click="runWithToast(() => requestRemoteDirectory(crumb.path))"
            >
              {{ crumb.label }}
            </button>
          </div>
          <p v-if="state.remoteDirectoryError" class="error-text">{{ state.remoteDirectoryError }}</p>
          <p v-if="state.remotePullStatus" class="transfer-detail">{{ state.remotePullStatus }}</p>
          <ul class="remote-share-list">
            <li v-for="entry in state.remoteDirectoryEntries" :key="entry.relativePath">
              <div class="remote-share-main">
                <strong>{{ entry.name }}</strong>
                <small>{{ formatSharedEntryMeta(entry) }}</small>
              </div>
              <div class="remote-share-actions">
                <el-button
                  v-if="entry.entryType === 'directory'"
                  plain
                  size="small"
                  :disabled="state.remoteDirectoryLoading"
                  @click="runWithToast(() => openRemoteDirectory(entry))"
                >
                  进入目录
                </el-button>
                <el-button
                  v-else
                  type="primary"
                  plain
                  size="small"
                  :disabled="!canBrowseRemoteDirectory"
                  @click="runWithToast(() => requestRemoteFile(entry))"
                >
                  拉取文件
                </el-button>
              </div>
            </li>
            <li v-if="state.remoteDirectoryLastUpdatedAt && !state.remoteDirectoryError && !state.remoteDirectoryEntries.length" class="empty-history">
              空目录
            </li>
          </ul>
        </div>
      </article>

      <article v-if="state.transferHistory.length" class="panel history-panel">
        <div class="panel-header">
          <h2>传输记录</h2>
          <span class="meta">{{ state.transferHistory.length }} 条记录</span>
        </div>
        <div class="action-row">
          <el-button plain :disabled="!canExportReceivedHistory" @click="runWithToast(exportReceivedHistoryToDirectory)">
            {{ isWebMode ? "批量下载已接收" : "批量导出已接收" }}
          </el-button>
          <el-button plain :disabled="!canClearTransferHistory" @click="clearTransferHistory">清空记录</el-button>
        </div>
        <ul class="history-list">
          <li v-for="entry in state.transferHistory" :key="entry.id">
            <div class="transfer-header">
              <strong>{{ entry.name }}</strong>
              <span class="tag-badge">{{ localizeTransferDirection(entry.direction) }}</span>
            </div>
            <p v-if="hasExtraRelativePath(entry)" class="path-text">{{ entry.relativePath }}</p>
            <div class="transfer-meta">
              <span>{{ formatBytes(entry.size) }}</span>
              <span>{{ entry.completedAt }}</span>
            </div>
            <p v-if="entry.savedPath" class="path-text">已保存到：{{ entry.savedPath }}</p>
            <p v-else-if="entry.direction === 'received' && !entry.cachedLocally" class="path-text">
              未缓存
            </p>
            <div v-if="hasReadableTransferPayload(entry)" class="action-row">
              <el-button type="primary" plain @click="runWithToast(() => saveTransferToDevice(entry))">
                {{ isWebMode ? "下载文件" : "保存到本机" }}
              </el-button>
            </div>
          </li>
        </ul>
      </article>
    </section>

    <section v-if="isWebMode && state.showAdvanced" class="panel web-signaling-panel">
      <div class="panel-header">
        <h2>信令与连接设置</h2>
      </div>
      <label class="field">
        <span>信令地址</span>
        <el-input v-model="state.signalUrl" placeholder="wss://your-domain/ws" />
      </label>
      <div class="row">
        <el-button plain :disabled="!state.defaultSignalUrl" @click="resetSignalUrlToDefault">
          恢复默认地址
        </el-button>
        <el-button plain :disabled="!canProbeSignalServer" @click="runWithToast(runSignalProbe)">
          {{ state.signalProbe.checking ? "检查中..." : "检查信令服务" }}
        </el-button>
        <el-button :disabled="!state.signalingConnected" @click="signalingClient?.sendPing()">
          心跳
        </el-button>
        <el-button @click="disconnectSignaling">断开信令</el-button>
      </div>
      <div class="room-invite-card">
        <div class="transfer-header">
          <strong>信令服务检查</strong>
          <span class="tag-badge">{{ state.signalProbe.reachable ? "可达" : state.signalProbe.checkedAt ? "异常" : "未检查" }}</span>
        </div>
        <div class="transfer-meta">
          <span>最后检查</span>
          <span>{{ signalProbeCheckedLabel }}</span>
        </div>
        <p class="path-text">目标地址：{{ state.signalProbe.checkedSignalUrl || normalizeSignalUrl(state.signalUrl) || "--" }}</p>
        <div class="transfer-meta">
          <span>/health</span>
          <span>
            {{
              state.signalProbe.health.ok
                ? `${state.signalProbe.health.statusText || "ok"} (${state.signalProbe.health.status})`
                : state.signalProbe.health.error || "--"
            }}
          </span>
        </div>
        <div class="transfer-meta">
          <span>/version</span>
          <span>
            {{
              state.signalProbe.version.ok
                ? state.signalProbe.version.version || "unknown"
                : state.signalProbe.version.error || "--"
            }}
          </span>
        </div>
        <p class="path-text">
          {{
            state.signalProbe.iceConfig.ok
              ? `ICE：${state.signalProbe.iceConfig.stunUrls.join(", ") || "未返回 ICE 地址"}`
              : `ICE 配置：${state.signalProbe.iceConfig.error || "--"}`
          }}
        </p>
        <div class="action-row">
          <el-button plain :disabled="!canCopySignalProbeSummary" @click="runWithToast(copySignalProbeSummary)">
            复制检查结果
          </el-button>
        </div>
      </div>
    </section>

    <dialog ref="manualCopyDialog" class="manual-copy" aria-label="手动复制" @close="manualCopyText = ''">
      <form method="dialog">
        <label for="manual-copy-text">请手动复制</label>
        <textarea id="manual-copy-text" autofocus readonly :value="manualCopyText" @focus="$event.target.select()" />
        <el-button type="primary" native-type="submit">关闭</el-button>
      </form>
    </dialog>

    <section v-if="state.showAdvanced" class="panel log-panel">
      <div class="panel-header">
        <h2>会话日志</h2>
        <span class="meta">本机 Peer ID {{ state.peerId }}</span>
      </div>
      <ul class="log-list">
        <li v-for="entry in state.logs" :key="entry.id">
          <span>{{ entry.at }}</span>
          <p>{{ entry.message }}</p>
        </li>
      </ul>
    </section>
  </div>
</template>
