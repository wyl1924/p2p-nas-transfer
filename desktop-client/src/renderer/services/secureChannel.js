const SECURE_CHANNEL_ALGORITHM = "ecdh-p256-hkdf-sha256-aes-256-gcm";
const SECURE_CHANNEL_INFO = new TextEncoder().encode("p2p-transfer/file-chunk-encryption");
const SECURE_CHANNEL_FRAME_VERSION = 1;
const SECURE_CHANNEL_IV_BYTES = 12;
const SECURE_CHANNEL_HEADER_BYTES = 1 + 4 + SECURE_CHANNEL_IV_BYTES;

function getSubtleCrypto() {
  if (!globalThis.crypto?.subtle) {
    throw new Error("当前运行环境不支持 Web Crypto");
  }

  return globalThis.crypto.subtle;
}

function encodeUtf8(value) {
  return new TextEncoder().encode(String(value ?? ""));
}

function toUint8Array(value) {
  if (value instanceof Uint8Array) {
    return value;
  }

  if (value instanceof ArrayBuffer) {
    return new Uint8Array(value);
  }

  if (ArrayBuffer.isView(value)) {
    return new Uint8Array(value.buffer, value.byteOffset, value.byteLength);
  }

  throw new Error("invalid binary payload");
}

function bytesToBase64(bytes) {
  if (typeof Buffer !== "undefined") {
    return Buffer.from(bytes).toString("base64");
  }

  let binary = "";
  for (const value of bytes) {
    binary += String.fromCharCode(value);
  }

  return btoa(binary);
}

function base64ToBytes(value) {
  if (!value) {
    throw new Error("public key is required");
  }

  if (typeof Buffer !== "undefined") {
    return new Uint8Array(Buffer.from(value, "base64"));
  }

  const binary = atob(value);
  return Uint8Array.from(binary, (char) => char.charCodeAt(0));
}

function compareBytes(left, right) {
  const a = toUint8Array(left);
  const b = toUint8Array(right);
  const size = Math.min(a.length, b.length);

  for (let index = 0; index < size; index += 1) {
    if (a[index] === b[index]) {
      continue;
    }

    return a[index] - b[index];
  }

  return a.length - b.length;
}

function buildChunkAdditionalData(transferId, chunkIndex) {
  return encodeUtf8(`${transferId || ""}:${chunkIndex}`);
}

async function deriveSalt(localPublicKey, remotePublicKey) {
  const subtle = getSubtleCrypto();
  const orderedKeys =
    compareBytes(localPublicKey, remotePublicKey) <= 0
      ? [localPublicKey, remotePublicKey]
      : [remotePublicKey, localPublicKey];

  const merged = new Uint8Array(orderedKeys[0].length + orderedKeys[1].length);
  merged.set(orderedKeys[0], 0);
  merged.set(orderedKeys[1], orderedKeys[0].length);

  return subtle.digest("SHA-256", merged);
}

export { SECURE_CHANNEL_ALGORITHM };

export class SecureChannel extends EventTarget {
  constructor() {
    super();
    this.reset();
  }

  isReady() {
    return Boolean(this.aesKey);
  }

  reset() {
    this.pendingKeyPair = null;
    this.localKeyPair = null;
    this.localPublicKey = null;
    this.remotePublicKey = null;
    this.aesKey = null;
  }

  async createHelloPayload() {
    await this.ensureLocalKeyPair();

    return {
      algorithm: SECURE_CHANNEL_ALGORITHM,
      publicKey: bytesToBase64(this.localPublicKey)
    };
  }

  async acceptHelloPayload(payload = {}) {
    if (payload.algorithm !== SECURE_CHANNEL_ALGORITHM) {
      throw new Error("对端使用了不兼容的端到端加密算法");
    }

    await this.ensureLocalKeyPair();

    const nextRemoteKey = base64ToBytes(payload.publicKey);
    if (this.remotePublicKey && compareBytes(this.remotePublicKey, nextRemoteKey) !== 0) {
      throw new Error("对端端到端加密公钥在同一会话中发生变化");
    }

    this.remotePublicKey = nextRemoteKey;
    await this.deriveKeyIfNeeded();
  }

  async waitUntilReady(timeoutMs = 5000) {
    if (this.isReady()) {
      return this.aesKey;
    }

    return new Promise((resolve, reject) => {
      const timeoutId = setTimeout(() => {
        cleanup();
        reject(new Error("端到端加密握手超时"));
      }, timeoutMs);

      const cleanup = () => {
        clearTimeout(timeoutId);
        this.removeEventListener("ready", handleReady);
      };

      const handleReady = () => {
        cleanup();
        resolve(this.aesKey);
      };

      this.addEventListener("ready", handleReady);
    });
  }

  async encryptChunk(buffer, { transferId, chunkIndex } = {}) {
    if (!Number.isInteger(chunkIndex) || chunkIndex <= 0) {
      throw new Error("chunkIndex must be a positive integer");
    }

    const key = await this.waitUntilReady();
    const plainBytes = toUint8Array(buffer);
    const iv = globalThis.crypto.getRandomValues(new Uint8Array(SECURE_CHANNEL_IV_BYTES));
    const additionalData = buildChunkAdditionalData(transferId, chunkIndex);
    const cipherBuffer = await getSubtleCrypto().encrypt(
      {
        name: "AES-GCM",
        iv,
        additionalData,
        tagLength: 128
      },
      key,
      plainBytes
    );

    const frame = new Uint8Array(SECURE_CHANNEL_HEADER_BYTES + cipherBuffer.byteLength);
    const view = new DataView(frame.buffer);
    frame[0] = SECURE_CHANNEL_FRAME_VERSION;
    view.setUint32(1, chunkIndex);
    frame.set(iv, 5);
    frame.set(new Uint8Array(cipherBuffer), SECURE_CHANNEL_HEADER_BYTES);
    return frame.buffer;
  }

  async decryptChunk(buffer, { transferId, expectedChunkIndex } = {}) {
    const encryptedBytes = toUint8Array(buffer);
    if (encryptedBytes.byteLength <= SECURE_CHANNEL_HEADER_BYTES) {
      throw new Error("收到的加密分片长度无效");
    }

    if (encryptedBytes[0] !== SECURE_CHANNEL_FRAME_VERSION) {
      throw new Error("收到的加密分片版本不受支持");
    }

    const view = new DataView(
      encryptedBytes.buffer,
      encryptedBytes.byteOffset,
      encryptedBytes.byteLength
    );
    const chunkIndex = view.getUint32(1);
    if (!Number.isInteger(chunkIndex) || chunkIndex <= 0) {
      throw new Error("收到的加密分片序号无效");
    }

    if (Number.isInteger(expectedChunkIndex) && expectedChunkIndex > 0 && chunkIndex !== expectedChunkIndex) {
      throw new Error(`收到的分片序号异常：期望 ${expectedChunkIndex}，实际 ${chunkIndex}`);
    }

    const iv = encryptedBytes.slice(5, SECURE_CHANNEL_HEADER_BYTES);
    const cipherBytes = encryptedBytes.slice(SECURE_CHANNEL_HEADER_BYTES);
    const additionalData = buildChunkAdditionalData(transferId, chunkIndex);
    const plainBuffer = await getSubtleCrypto().decrypt(
      {
        name: "AES-GCM",
        iv,
        additionalData,
        tagLength: 128
      },
      await this.waitUntilReady(),
      cipherBytes
    );

    return {
      chunkIndex,
      buffer: plainBuffer
    };
  }

  async ensureLocalKeyPair() {
    if (this.localKeyPair && this.localPublicKey) {
      return;
    }

    // Both hello handlers can run while Web Crypto is still generating our first key pair.
    if (!this.pendingKeyPair) {
      this.pendingKeyPair = getSubtleCrypto()
        .generateKey({ name: "ECDH", namedCurve: "P-256" }, true, ["deriveBits"])
        .then(async (pair) => ({
          pair,
          publicKey: new Uint8Array(await getSubtleCrypto().exportKey("raw", pair.publicKey))
        }));
    }

    const pending = this.pendingKeyPair;
    try {
      const { pair, publicKey } = await pending;
      if (pending !== this.pendingKeyPair) throw new Error("会话已重置");
      this.localKeyPair = pair;
      this.localPublicKey = publicKey;
    } catch (error) {
      if (pending === this.pendingKeyPair) this.pendingKeyPair = null;
      throw error;
    }
  }

  async deriveKeyIfNeeded() {
    if (this.aesKey || !this.localKeyPair || !this.remotePublicKey) {
      return this.aesKey;
    }

    const remotePublicKey = await getSubtleCrypto().importKey(
      "raw",
      this.remotePublicKey,
      {
        name: "ECDH",
        namedCurve: "P-256"
      },
      false,
      []
    );

    const sharedSecret = await getSubtleCrypto().deriveBits(
      {
        name: "ECDH",
        public: remotePublicKey
      },
      this.localKeyPair.privateKey,
      256
    );

    const hkdfKey = await getSubtleCrypto().importKey("raw", sharedSecret, "HKDF", false, [
      "deriveKey"
    ]);
    const salt = await deriveSalt(this.localPublicKey, this.remotePublicKey);
    this.aesKey = await getSubtleCrypto().deriveKey(
      {
        name: "HKDF",
        hash: "SHA-256",
        salt,
        info: SECURE_CHANNEL_INFO
      },
      hkdfKey,
      {
        name: "AES-GCM",
        length: 256
      },
      false,
      ["encrypt", "decrypt"]
    );

    this.dispatchEvent(new Event("ready"));
    return this.aesKey;
  }
}
