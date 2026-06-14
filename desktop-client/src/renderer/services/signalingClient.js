import { assertEnvelope, createEnvelope } from "@p2p/shared-protocol";

export class SignalingClient extends EventTarget {
  constructor(url) {
    super();
    this.url = url;
    this.socket = null;
  }

  async connect() {
    if (this.socket && this.socket.readyState === WebSocket.OPEN) {
      return;
    }

    await new Promise((resolve, reject) => {
      const socket = new WebSocket(this.url);
      this.socket = socket;

      socket.addEventListener("open", () => {
        this.dispatchEvent(new Event("open"));
        resolve();
      });

      socket.addEventListener("error", (event) => {
        this.dispatchEvent(new CustomEvent("error", { detail: event }));
        reject(new Error("failed to connect to signaling server"));
      });

      socket.addEventListener("close", () => {
        this.dispatchEvent(new Event("close"));
      });

      socket.addEventListener("message", (event) => {
        const payload = JSON.parse(event.data);
        this.dispatchEvent(
          new CustomEvent("message", {
            detail: assertEnvelope(payload)
          })
        );
      });
    });
  }

  disconnect() {
    if (!this.socket) {
      return;
    }

    this.socket.close();
    this.socket = null;
  }

  createRoom(payload = {}) {
    this.send(createEnvelope("create_room", payload));
  }

  joinRoom(roomId) {
    this.send(createEnvelope("join_room", { roomId }));
  }

  sendOffer(payload) {
    this.send(createEnvelope("offer", payload));
  }

  sendAnswer(payload) {
    this.send(createEnvelope("answer", payload));
  }

  sendIceCandidate(payload) {
    this.send(createEnvelope("ice_candidate", payload));
  }

  sendPing() {
    this.send(createEnvelope("ping", { sentAt: Date.now() }));
  }

  send(message) {
    if (!this.socket || this.socket.readyState !== WebSocket.OPEN) {
      throw new Error("signaling connection is not open");
    }

    this.socket.send(JSON.stringify(message));
  }
}

