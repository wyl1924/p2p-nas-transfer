package com.p2p.transfer.android.core.crypto

import com.p2p.transfer.android.core.protocol.SecureHelloPayload
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

private const val SECURE_CHANNEL_FRAME_VERSION: Byte = 1
private const val SECURE_CHANNEL_IV_BYTES = 12
private const val SECURE_CHANNEL_HEADER_BYTES = 1 + 4 + SECURE_CHANNEL_IV_BYTES
private const val P256_UNCOMPRESSED_PUBLIC_KEY_PREFIX: Byte = 0x04
private val SECURE_CHANNEL_INFO = "p2p-transfer/file-chunk-encryption".toByteArray(StandardCharsets.UTF_8)
private val secureRandom = SecureRandom()

data class DecryptedChunk(
  val chunkIndex: Int,
  val bytes: ByteArray,
)

class SecureChannel {
  companion object {
    const val ALGORITHM = "ecdh-p256-hkdf-sha256-aes-256-gcm"
    private const val P256_PUBLIC_KEY_BYTES = 65
    private const val P256_COORDINATE_BYTES = 32
  }

  private var localKeyPair: KeyPair? = null
  private var localPublicKey: ByteArray? = null
  private var remotePublicKey: ByteArray? = null
  private var aesKey: SecretKey? = null

  fun isReady(): Boolean = aesKey != null

  fun reset() {
    localKeyPair = null
    localPublicKey = null
    remotePublicKey = null
    aesKey = null
  }

  fun createHelloPayload(): SecureHelloPayload {
    ensureLocalKeyPair()
    return SecureHelloPayload(
      algorithm = ALGORITHM,
      publicKey = Base64.getEncoder().encodeToString(requireNotNull(localPublicKey)),
    )
  }

  fun acceptHelloPayload(payload: SecureHelloPayload) {
    require(payload.algorithm == ALGORITHM) { "对端使用了不兼容的端到端加密算法" }

    ensureLocalKeyPair()

    val nextRemoteKey = decodeBase64(payload.publicKey)
    val currentRemoteKey = remotePublicKey
    if (currentRemoteKey != null && !currentRemoteKey.contentEquals(nextRemoteKey)) {
      throw IllegalArgumentException("对端端到端加密公钥在同一会话中发生变化")
    }

    remotePublicKey = nextRemoteKey
    deriveKeyIfNeeded()
  }

  fun encryptChunk(buffer: ByteArray, transferId: String?, chunkIndex: Int): ByteArray {
    require(chunkIndex > 0) { "chunkIndex must be a positive integer" }

    val key = requireNotNull(aesKey) { "端到端加密握手尚未完成" }
    val iv = ByteArray(SECURE_CHANNEL_IV_BYTES)
    secureRandom.nextBytes(iv)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
    cipher.updateAAD(buildChunkAdditionalData(transferId, chunkIndex))
    val cipherBytes = cipher.doFinal(buffer)

    val frame = ByteBuffer.allocate(SECURE_CHANNEL_HEADER_BYTES + cipherBytes.size)
    frame.put(SECURE_CHANNEL_FRAME_VERSION)
    frame.putInt(chunkIndex)
    frame.put(iv)
    frame.put(cipherBytes)
    return frame.array()
  }

  fun decryptChunk(buffer: ByteArray, transferId: String?, expectedChunkIndex: Int? = null): DecryptedChunk {
    require(buffer.size > SECURE_CHANNEL_HEADER_BYTES) { "收到的加密分片长度无效" }
    require(buffer[0] == SECURE_CHANNEL_FRAME_VERSION) { "收到的加密分片版本不受支持" }

    val frame = ByteBuffer.wrap(buffer)
    frame.get()
    val chunkIndex = frame.int
    require(chunkIndex > 0) { "收到的加密分片序号无效" }

    if (expectedChunkIndex != null && expectedChunkIndex > 0 && chunkIndex != expectedChunkIndex) {
      throw IllegalArgumentException("收到的分片序号异常：期望 $expectedChunkIndex，实际 $chunkIndex")
    }

    val iv = ByteArray(SECURE_CHANNEL_IV_BYTES)
    frame.get(iv)
    val cipherBytes = ByteArray(frame.remaining())
    frame.get(cipherBytes)

    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, requireNotNull(aesKey) { "端到端加密握手尚未完成" }, GCMParameterSpec(128, iv))
    cipher.updateAAD(buildChunkAdditionalData(transferId, chunkIndex))
    val plainBytes = cipher.doFinal(cipherBytes)

    return DecryptedChunk(
      chunkIndex = chunkIndex,
      bytes = plainBytes,
    )
  }

  private fun ensureLocalKeyPair() {
    if (localKeyPair != null && localPublicKey != null) {
      return
    }

    val generator = KeyPairGenerator.getInstance("EC")
    generator.initialize(ECGenParameterSpec("secp256r1"))
    localKeyPair = generator.generateKeyPair()
    localPublicKey = exportRawPublicKey(requireNotNull(localKeyPair).public)
  }

  private fun deriveKeyIfNeeded() {
    if (aesKey != null || localKeyPair == null || remotePublicKey == null || localPublicKey == null) {
      return
    }

    val remoteKey = importRawPublicKey(requireNotNull(remotePublicKey))
    val keyAgreement = KeyAgreement.getInstance("ECDH")
    keyAgreement.init(requireNotNull(localKeyPair).private)
    keyAgreement.doPhase(remoteKey, true)
    val sharedSecret = keyAgreement.generateSecret()

    val salt = deriveSalt(requireNotNull(localPublicKey), requireNotNull(remotePublicKey))
    val derivedBytes = hkdfSha256(
      ikm = sharedSecret,
      salt = salt,
      info = SECURE_CHANNEL_INFO,
      size = 32,
    )

    aesKey = SecretKeySpec(derivedBytes, "AES")
  }

  private fun exportRawPublicKey(publicKey: PublicKey): ByteArray {
    val ecPublicKey = publicKey as? ECPublicKey ?: error("public key is not an EC key")
    val x = ecPublicKey.w.affineX.toFixedLengthBytes(P256_COORDINATE_BYTES)
    val y = ecPublicKey.w.affineY.toFixedLengthBytes(P256_COORDINATE_BYTES)

    return byteArrayOf(P256_UNCOMPRESSED_PUBLIC_KEY_PREFIX) + x + y
  }

  private fun importRawPublicKey(rawKey: ByteArray): PublicKey {
    require(rawKey.size == P256_PUBLIC_KEY_BYTES) { "public key is invalid" }
    require(rawKey[0] == P256_UNCOMPRESSED_PUBLIC_KEY_PREFIX) { "public key format is invalid" }

    val x = BigInteger(1, rawKey.copyOfRange(1, 1 + P256_COORDINATE_BYTES))
    val y = BigInteger(1, rawKey.copyOfRange(1 + P256_COORDINATE_BYTES, rawKey.size))
    val params = ecParameters()
    val spec = ECPublicKeySpec(ECPoint(x, y), params)
    return KeyFactory.getInstance("EC").generatePublic(spec)
  }

  private fun ecParameters() =
    AlgorithmParameters.getInstance("EC").apply {
      init(ECGenParameterSpec("secp256r1"))
    }.getParameterSpec(java.security.spec.ECParameterSpec::class.java)

  private fun deriveSalt(local: ByteArray, remote: ByteArray): ByteArray {
    val orderedKeys = if (compareUnsigned(local, remote) <= 0) listOf(local, remote) else listOf(remote, local)
    return MessageDigest.getInstance("SHA-256").digest(orderedKeys[0] + orderedKeys[1])
  }

  private fun buildChunkAdditionalData(transferId: String?, chunkIndex: Int): ByteArray {
    return "${transferId.orEmpty()}:$chunkIndex".toByteArray(StandardCharsets.UTF_8)
  }

  private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, size: Int): ByteArray {
    val prk = hmacSha256(salt, ikm)
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(prk, "HmacSHA256"))

    val okm = ByteArray(size)
    var generatedBytes = 0
    var previousBlock = ByteArray(0)
    var counter: Byte = 1

    while (generatedBytes < size) {
      mac.reset()
      mac.update(previousBlock)
      mac.update(info)
      mac.update(counter)
      previousBlock = mac.doFinal()

      val bytesToCopy = minOf(previousBlock.size, size - generatedBytes)
      previousBlock.copyInto(okm, destinationOffset = generatedBytes, endIndex = bytesToCopy)
      generatedBytes += bytesToCopy
      counter = (counter + 1).toByte()
    }

    return okm
  }

  private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
  }

  private fun compareUnsigned(left: ByteArray, right: ByteArray): Int {
    val size = minOf(left.size, right.size)
    for (index in 0 until size) {
      val leftValue = left[index].toInt() and 0xFF
      val rightValue = right[index].toInt() and 0xFF
      if (leftValue != rightValue) {
        return leftValue - rightValue
      }
    }

    return left.size - right.size
  }

  private fun BigInteger.toFixedLengthBytes(size: Int): ByteArray {
    val raw = toByteArray()
    return when {
      raw.size == size -> raw
      raw.size == size + 1 && raw.first() == 0.toByte() -> raw.copyOfRange(1, raw.size)
      raw.size < size -> ByteArray(size - raw.size) + raw
      else -> raw.copyOfRange(raw.size - size, raw.size)
    }
  }

  private fun decodeBase64(value: String): ByteArray {
    require(value.isNotBlank()) { "public key is required" }
    return Base64.getDecoder().decode(value)
  }
}
