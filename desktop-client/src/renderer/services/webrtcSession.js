function toStatsEntries(statsReport) {
  if (!statsReport) {
    return [];
  }

  if (typeof statsReport.values === "function") {
    return Array.from(statsReport.values());
  }

  if (Array.isArray(statsReport)) {
    return statsReport;
  }

  if (typeof statsReport[Symbol.iterator] === "function") {
    return Array.from(statsReport);
  }

  if (typeof statsReport === "object") {
    return Object.values(statsReport);
  }

  return [];
}

function formatCandidateAddress(candidate) {
  const normalizedCandidate = candidate ?? {};
  const address = normalizedCandidate.address || normalizedCandidate.ip || "";
  const port = Number(normalizedCandidate.port);

  if (address && Number.isFinite(port) && port > 0) {
    return `${address}:${port}`;
  }

  return address || normalizedCandidate.url || "";
}

function inferConnectionRoute(localCandidateType, remoteCandidateType) {
  if (localCandidateType === "relay" || remoteCandidateType === "relay") {
    return "turn_relay";
  }

  if (localCandidateType === "host" && remoteCandidateType === "host") {
    return "lan_host";
  }

  if (
    ["srflx", "prflx"].includes(localCandidateType) ||
    ["srflx", "prflx"].includes(remoteCandidateType)
  ) {
    return "public_p2p";
  }

  if (localCandidateType || remoteCandidateType) {
    return "direct_unknown";
  }

  return "unknown";
}

function normalizeCandidateTypes(candidateTypes = []) {
  const knownOrder = ["host", "srflx", "prflx", "relay"];
  const normalized = [];

  for (const candidateType of candidateTypes) {
    const nextType = String(candidateType || "").trim().toLowerCase();
    if (!nextType || normalized.includes(nextType)) {
      continue;
    }

    normalized.push(nextType);
  }

  normalized.sort((left, right) => {
    const leftIndex = knownOrder.indexOf(left);
    const rightIndex = knownOrder.indexOf(right);

    if (leftIndex === -1 && rightIndex === -1) {
      return left.localeCompare(right);
    }

    if (leftIndex === -1) {
      return 1;
    }

    if (rightIndex === -1) {
      return -1;
    }

    return leftIndex - rightIndex;
  });

  return normalized;
}

function parseCandidateTypeFromLine(candidateLine = "") {
  const match = String(candidateLine).match(/\btyp\s+(host|srflx|prflx|relay)\b/i);
  return match ? match[1].toLowerCase() : "";
}

export function summarizeCandidateTypesFromSdp(sdp = "") {
  const lines = String(sdp)
    .split(/\r?\n/u)
    .map((line) => line.trim())
    .filter(Boolean);

  const candidateTypes = lines
    .filter((line) => line.startsWith("a=candidate:") || line.startsWith("candidate:"))
    .map((line) => parseCandidateTypeFromLine(line))
    .filter(Boolean);

  return normalizeCandidateTypes(candidateTypes);
}

export function summarizeConnectionDiagnostics(statsReport, extras = {}) {
  const statsEntries = toStatsEntries(statsReport);
  const statsById = new Map(statsEntries.filter((entry) => entry?.id).map((entry) => [entry.id, entry]));
  const transport = statsEntries.find((entry) => entry?.type === "transport" && entry.selectedCandidatePairId) ?? null;
  const selectedCandidatePair =
    (transport?.selectedCandidatePairId && statsById.get(transport.selectedCandidatePairId)) ||
    statsEntries.find(
      (entry) =>
        entry?.type === "candidate-pair" &&
        (entry.selected || (entry.nominated && ["succeeded", "in-progress"].includes(entry.state)))
    ) ||
    null;
  const localCandidate =
    (selectedCandidatePair?.localCandidateId && statsById.get(selectedCandidatePair.localCandidateId)) || null;
  const remoteCandidate =
    (selectedCandidatePair?.remoteCandidateId && statsById.get(selectedCandidatePair.remoteCandidateId)) || null;
  const currentRoundTripTimeMs = Number.isFinite(selectedCandidatePair?.currentRoundTripTime)
    ? Math.round(selectedCandidatePair.currentRoundTripTime * 1000)
    : null;

  return {
    available: Boolean(selectedCandidatePair || localCandidate || remoteCandidate),
    selectedCandidatePairId: selectedCandidatePair?.id || "",
    candidatePairState: selectedCandidatePair?.state || "",
    localCandidateType: localCandidate?.candidateType || "",
    remoteCandidateType: remoteCandidate?.candidateType || "",
    localCandidateAddress: formatCandidateAddress(localCandidate),
    remoteCandidateAddress: formatCandidateAddress(remoteCandidate),
    localNetworkType: localCandidate?.networkType || "",
    remoteNetworkType: remoteCandidate?.networkType || "",
    transportProtocol: localCandidate?.protocol || remoteCandidate?.protocol || "",
    currentRoundTripTimeMs,
    bytesSent: Number(selectedCandidatePair?.bytesSent) || 0,
    bytesReceived: Number(selectedCandidatePair?.bytesReceived) || 0,
    channelBufferedAmount: Number(extras.channelBufferedAmount) || 0,
    channelOpen: Boolean(extras.channelOpen),
    observedLocalCandidateTypes: normalizeCandidateTypes(extras.observedLocalCandidateTypes),
    observedRemoteCandidateTypes: normalizeCandidateTypes(extras.observedRemoteCandidateTypes),
    route: inferConnectionRoute(localCandidate?.candidateType || "", remoteCandidate?.candidateType || "")
  };
}

export class WebRTCSession extends EventTarget {
  constructor({ iceServers = [], lanOnly = false, iceGatheringTimeoutMs = 5000 }) {
    super();
    this.iceServers = lanOnly ? [] : iceServers;
    this.iceGatheringTimeoutMs = iceGatheringTimeoutMs;
    this.peerConnection = null;
    this.controlChannel = null;
    this.bufferedAmountLowThreshold = 256 * 1024;
  }

  async createOffer() {
    this.ensurePeerConnection();

    const channel = this.peerConnection.createDataChannel("control", {
      ordered: true
    });
    this.attachDataChannel(channel);

    const offer = await this.peerConnection.createOffer();
    await this.peerConnection.setLocalDescription(offer);
    await this.waitForIceGatheringComplete();

    return this.peerConnection.localDescription;
  }

  async acceptOffer(offerPayload) {
    this.ensurePeerConnection();
    await this.peerConnection.setRemoteDescription(
      new RTCSessionDescription({
        type: "offer",
        sdp: offerPayload.sdp
      })
    );

    const answer = await this.peerConnection.createAnswer();
    await this.peerConnection.setLocalDescription(answer);
    await this.waitForIceGatheringComplete();

    return this.peerConnection.localDescription;
  }

  async acceptAnswer(answerPayload) {
    this.ensurePeerConnection();
    await this.peerConnection.setRemoteDescription(
      new RTCSessionDescription({
        type: "answer",
        sdp: answerPayload.sdp
      })
    );
  }

  sendJSON(payload) {
    if (!this.controlChannel || this.controlChannel.readyState !== "open") {
      throw new Error("data channel is not open");
    }

    this.controlChannel.send(JSON.stringify(payload));
  }

  sendBinary(payload) {
    if (!this.controlChannel || this.controlChannel.readyState !== "open") {
      throw new Error("data channel is not open");
    }

    this.controlChannel.send(payload);
  }

  isChannelOpen() {
    return this.controlChannel?.readyState === "open";
  }

  async waitForChannelOpen(timeoutMs = 15000) {
    if (this.isChannelOpen()) {
      return;
    }

    await new Promise((resolve, reject) => {
      const timeoutId = setTimeout(() => {
        cleanup();
        reject(new Error("timed out waiting for peer data channel"));
      }, timeoutMs);

      const cleanup = () => {
        clearTimeout(timeoutId);
        this.removeEventListener("channel-open", handleOpen);
        this.removeEventListener("channel-close", handleClose);
        this.removeEventListener("connection-state", handleConnectionState);
      };

      const handleOpen = () => {
        cleanup();
        resolve();
      };

      const handleClose = () => {
        cleanup();
        reject(new Error("peer data channel closed before becoming ready"));
      };

      const handleConnectionState = (event) => {
        if (!["failed", "closed"].includes(event.detail)) {
          return;
        }

        cleanup();
        reject(new Error(`peer connection ${event.detail} before data channel opened`));
      };

      this.addEventListener("channel-open", handleOpen);
      this.addEventListener("channel-close", handleClose);
      this.addEventListener("connection-state", handleConnectionState);
    });
  }

  async waitForBufferedAmountLow(limit = 1024 * 1024) {
    if (!this.controlChannel) {
      return;
    }

    if (this.controlChannel.bufferedAmount <= limit) {
      return;
    }

    await new Promise((resolve) => {
      const channel = this.controlChannel;
      channel.bufferedAmountLowThreshold = Math.min(limit, this.bufferedAmountLowThreshold);

      const handleLow = () => {
        channel.removeEventListener("bufferedamountlow", handleLow);
        resolve();
      };

      channel.addEventListener("bufferedamountlow", handleLow);
    });
  }

  close() {
    if (this.controlChannel) {
      this.controlChannel.close();
      this.controlChannel = null;
    }

    if (this.peerConnection) {
      this.peerConnection.close();
      this.peerConnection = null;
    }
  }

  async getConnectionDiagnostics() {
    const observedLocalCandidateTypes = summarizeCandidateTypesFromSdp(this.peerConnection?.localDescription?.sdp || "");
    const observedRemoteCandidateTypes = summarizeCandidateTypesFromSdp(this.peerConnection?.remoteDescription?.sdp || "");

    if (!this.peerConnection || typeof this.peerConnection.getStats !== "function") {
      return summarizeConnectionDiagnostics(null, {
        channelBufferedAmount: this.controlChannel?.bufferedAmount ?? 0,
        channelOpen: this.isChannelOpen(),
        observedLocalCandidateTypes,
        observedRemoteCandidateTypes
      });
    }

    const statsReport = await this.peerConnection.getStats();
    return summarizeConnectionDiagnostics(statsReport, {
      channelBufferedAmount: this.controlChannel?.bufferedAmount ?? 0,
      channelOpen: this.isChannelOpen(),
      observedLocalCandidateTypes,
      observedRemoteCandidateTypes
    });
  }

  ensurePeerConnection() {
    if (this.peerConnection) {
      return;
    }

    this.peerConnection = new RTCPeerConnection({
      iceServers: this.iceServers
    });

    this.peerConnection.onconnectionstatechange = () => {
      this.dispatchEvent(
        new CustomEvent("connection-state", {
          detail: this.peerConnection.connectionState
        })
      );
    };

    this.peerConnection.oniceconnectionstatechange = () => {
      this.dispatchEvent(
        new CustomEvent("ice-state", {
          detail: this.peerConnection.iceConnectionState
        })
      );
    };

    this.peerConnection.ondatachannel = (event) => {
      this.attachDataChannel(event.channel);
    };
  }

  attachDataChannel(channel) {
    this.controlChannel = channel;
    channel.binaryType = "arraybuffer";
    channel.bufferedAmountLowThreshold = this.bufferedAmountLowThreshold;

    channel.onopen = () => {
      this.dispatchEvent(new Event("channel-open"));
    };

    channel.onclose = () => {
      this.dispatchEvent(new Event("channel-close"));
    };

    channel.onmessage = (event) => {
      let payload = event.data;
      try {
        payload = JSON.parse(event.data);
      } catch {
        payload = event.data;
      }

      this.dispatchEvent(new CustomEvent("channel-message", { detail: payload }));
    };
  }

  async waitForIceGatheringComplete(timeoutMs = this.iceGatheringTimeoutMs) {
    if (!this.peerConnection) {
      return;
    }

    if (this.peerConnection.iceGatheringState === "complete") {
      return;
    }

    await new Promise((resolve) => {
      const peerConnection = this.peerConnection;
      let timeoutId = null;

      const finish = () => {
        if (timeoutId) {
          clearTimeout(timeoutId);
          timeoutId = null;
        }
        peerConnection.removeEventListener("icegatheringstatechange", handler);
        resolve();
      };

      const handler = () => {
        if (peerConnection.iceGatheringState === "complete") {
          finish();
        }
      };

      if (Number.isFinite(timeoutMs) && timeoutMs > 0) {
        timeoutId = setTimeout(finish, timeoutMs);
      }

      peerConnection.addEventListener("icegatheringstatechange", handler);
    });
  }
}
