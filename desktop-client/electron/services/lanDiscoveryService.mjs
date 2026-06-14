import dgram from "node:dgram";
import { EventEmitter } from "node:events";

import {
  DISCOVERY_ANNOUNCE_INTERVAL_MS,
  DISCOVERY_MULTICAST_ADDRESS,
  DISCOVERY_PEER_TTL_MS,
  DISCOVERY_PORT,
  createDiscoveryAnnouncement,
  parseDiscoveryAnnouncement
} from "@p2p/shared-protocol";

export class LanDiscoveryService extends EventEmitter {
  constructor({ peerId }) {
    super();
    this.peerId = peerId;
    this.socket = null;
    this.announceTimer = null;
    this.pruneTimer = null;
    this.metadata = null;
    this.peers = new Map();
  }

  async start({ deviceName, signalPort, pairingToken, pairingCode, expiresAt }) {
    this.metadata = {
      deviceName,
      signalPort,
      pairingToken,
      pairingCode,
      expiresAt
    };

    if (this.socket) {
      await this.announceNow();
      return;
    }

    const socket = dgram.createSocket({ type: "udp4", reuseAddr: true });

    socket.on("error", (error) => {
      this.emit("error", error);
    });

    socket.on("message", (message, remoteInfo) => {
      this.handleMessage(message, remoteInfo);
    });

    await new Promise((resolve, reject) => {
      socket.once("listening", resolve);
      socket.once("error", reject);
      socket.bind(DISCOVERY_PORT);
    });

    socket.addMembership(DISCOVERY_MULTICAST_ADDRESS);
    socket.setMulticastTTL(1);
    socket.setMulticastLoopback(true);

    this.socket = socket;
    this.announceTimer = setInterval(() => {
      void this.announceNow();
    }, DISCOVERY_ANNOUNCE_INTERVAL_MS);
    this.pruneTimer = setInterval(() => {
      this.prunePeers();
    }, 1000);

    await this.announceNow();
  }

  async stop() {
    if (this.announceTimer) {
      clearInterval(this.announceTimer);
      this.announceTimer = null;
    }

    if (this.pruneTimer) {
      clearInterval(this.pruneTimer);
      this.pruneTimer = null;
    }

    this.peers.clear();
    this.emitPeersUpdated();

    if (!this.socket) {
      return;
    }

    const socket = this.socket;
    this.socket = null;

    await new Promise((resolve) => {
      socket.close(() => resolve());
    });
  }

  listPeers() {
    return Array.from(this.peers.values()).sort((left, right) =>
      left.deviceName.localeCompare(right.deviceName)
    );
  }

  async announceNow() {
    if (!this.socket || !this.metadata) {
      return;
    }

    const payload = createDiscoveryAnnouncement({
      peerId: this.peerId,
      deviceName: this.metadata.deviceName,
      signalPort: this.metadata.signalPort,
      pairingToken: this.metadata.pairingToken,
      pairingCode: this.metadata.pairingCode,
      expiresAt: this.metadata.expiresAt
    });

    const data = Buffer.from(JSON.stringify(payload), "utf8");

    await new Promise((resolve, reject) => {
      this.socket.send(
        data,
        DISCOVERY_PORT,
        DISCOVERY_MULTICAST_ADDRESS,
        (error) => (error ? reject(error) : resolve())
      );
    });
  }

  handleMessage(message, remoteInfo) {
    let payload;

    try {
      payload = parseDiscoveryAnnouncement(message);
    } catch {
      return;
    }

    if (payload.peerId === this.peerId) {
      return;
    }

    this.peers.set(payload.peerId, {
      peerId: payload.peerId,
      deviceName: payload.deviceName,
      signalPort: payload.signalPort,
      pairingToken: payload.pairingToken,
      pairingCode: payload.pairingCode,
      expiresAt: payload.expiresAt,
      address: remoteInfo.address,
      lastSeenAt: Date.now()
    });

    this.emitPeersUpdated();
  }

  prunePeers() {
    const now = Date.now();
    let changed = false;

    for (const [peerId, peer] of this.peers.entries()) {
      if (now - peer.lastSeenAt > DISCOVERY_PEER_TTL_MS) {
        this.peers.delete(peerId);
        changed = true;
      }
    }

    if (changed) {
      this.emitPeersUpdated();
    }
  }

  emitPeersUpdated() {
    this.emit("peers-updated", this.listPeers());
  }
}
