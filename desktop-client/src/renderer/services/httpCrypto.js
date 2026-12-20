// Loaded only on HTTP origins without SubtleCrypto. Keep the Web Crypto wire format.
import { gcm } from "@noble/ciphers/aes.js";
import { p256 } from "@noble/curves/nist.js";
import { hkdf } from "@noble/hashes/hkdf.js";
import { sha256 } from "@noble/hashes/sha2.js";

export function generateKeyPair() {
  const privateKey = p256.utils.randomSecretKey();
  return { privateKey, publicKey: p256.getPublicKey(privateKey, false) };
}

export function deriveKey(privateKey, remoteBytes, salt, info) {
  if (remoteBytes.length !== 65 || remoteBytes[0] !== 4) {
    throw new Error("无效的 P-256 公钥");
  }
  // Web Crypto's ECDH deriveBits returns the 32-byte X coordinate.
  const shared = p256.getSharedSecret(privateKey, remoteBytes, true);
  try {
    return hkdf(sha256, shared.subarray(1), salt, info, 32);
  } finally {
    shared.fill(0);
  }
}

export async function digest(bytes) {
  const hash = sha256.create();
  const block = 4 * 1024 * 1024;
  for (let offset = 0; offset < bytes.length; offset += block) {
    if (offset) await new Promise((resolve) => setTimeout(resolve, 0));
    hash.update(bytes.subarray(offset, offset + block));
  }
  return hash.digest().buffer;
}

export function encrypt(key, iv, additionalData, bytes) {
  return gcm(key, iv, additionalData).encrypt(bytes).buffer;
}

export function decrypt(key, iv, additionalData, bytes) {
  const plain = gcm(key, iv, additionalData).decrypt(bytes);
  return plain.buffer.slice(plain.byteOffset, plain.byteOffset + plain.byteLength);
}
