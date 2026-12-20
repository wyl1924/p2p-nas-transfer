// Keep native Web Crypto whenever the browser exposes it, including localhost.
export function canUseTransferCrypto({
  cryptoObj = globalThis.crypto,
  protocol = globalThis.location?.protocol
} = {}) {
  return typeof cryptoObj?.getRandomValues === "function" && Boolean(cryptoObj.subtle || protocol === "http:");
}

export async function loadTransferCrypto({
  cryptoObj = globalThis.crypto,
  protocol = globalThis.location?.protocol
} = {}) {
  if (!canUseTransferCrypto({ cryptoObj, protocol })) {
    throw new Error("浏览器不支持文件加密");
  }
  const subtle = cryptoObj.subtle;
  if (!subtle) {
    return import("./httpCrypto.js");
  }

  return {
    async generateKeyPair() {
      const pair = await subtle.generateKey({ name: "ECDH", namedCurve: "P-256" }, false, ["deriveBits"]);
      const publicKey = new Uint8Array(await subtle.exportKey("raw", pair.publicKey));
      return { privateKey: pair.privateKey, publicKey };
    },

    async deriveKey(privateKey, remoteBytes, salt, info) {
      const remoteKey = await subtle.importKey(
        "raw", remoteBytes, { name: "ECDH", namedCurve: "P-256" }, false, []
      );
      const secret = await subtle.deriveBits({ name: "ECDH", public: remoteKey }, privateKey, 256);
      const hkdfKey = await subtle.importKey("raw", secret, "HKDF", false, ["deriveKey"]);
      return subtle.deriveKey(
        { name: "HKDF", hash: "SHA-256", salt, info },
        hkdfKey,
        { name: "AES-GCM", length: 256 },
        false,
        ["encrypt", "decrypt"]
      );
    },

    digest(bytes) {
      return subtle.digest("SHA-256", bytes);
    },

    encrypt(key, iv, additionalData, bytes) {
      return subtle.encrypt({ name: "AES-GCM", iv, additionalData, tagLength: 128 }, key, bytes);
    },

    decrypt(key, iv, additionalData, bytes) {
      return subtle.decrypt({ name: "AES-GCM", iv, additionalData, tagLength: 128 }, key, bytes);
    }
  };
}
