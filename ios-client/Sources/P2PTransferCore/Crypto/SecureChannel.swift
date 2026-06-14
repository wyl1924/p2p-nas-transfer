import CryptoKit
import Foundation

private let secureChannelFrameVersion: UInt8 = 1
private let secureChannelIVBytes = 12
private let secureChannelHeaderBytes = 1 + 4 + secureChannelIVBytes

struct DecryptedChunk: Equatable {
    let chunkIndex: Int
    let bytes: Data
}

enum SecureChannelError: Error, LocalizedError {
    case incompatibleAlgorithm
    case remoteKeyChanged
    case handshakeNotReady
    case invalidFrame
    case invalidChunkIndex

    var errorDescription: String? {
        switch self {
        case .incompatibleAlgorithm:
            "对端使用了不兼容的端到端加密算法"
        case .remoteKeyChanged:
            "对端端到端加密公钥在同一会话中发生变化"
        case .handshakeNotReady:
            "端到端加密握手尚未完成"
        case .invalidFrame:
            "收到的加密分片长度或版本无效"
        case .invalidChunkIndex:
            "收到的加密分片序号无效"
        }
    }
}

final class SecureChannel {
    static let algorithm = "ecdh-p256-hkdf-sha256-aes-256-gcm"

    private var localPrivateKey: P256.KeyAgreement.PrivateKey?
    private var localPublicKey: Data?
    private var remotePublicKey: Data?
    private var aesKey: SymmetricKey?

    func isReady() -> Bool {
        aesKey != nil
    }

    func reset() {
        localPrivateKey = nil
        localPublicKey = nil
        remotePublicKey = nil
        aesKey = nil
    }

    func createHelloPayload() -> SecureHelloPayload {
        ensureLocalKeyPair()
        return SecureHelloPayload(
            algorithm: Self.algorithm,
            publicKey: (localPublicKey ?? Data()).base64EncodedString()
        )
    }

    func acceptHelloPayload(_ payload: SecureHelloPayload) throws {
        guard payload.algorithm == Self.algorithm else {
            throw SecureChannelError.incompatibleAlgorithm
        }
        ensureLocalKeyPair()
        guard let nextRemoteKey = Data(base64Encoded: payload.publicKey) else {
            throw SecureChannelError.remoteKeyChanged
        }
        if let currentRemoteKey = remotePublicKey, currentRemoteKey != nextRemoteKey {
            throw SecureChannelError.remoteKeyChanged
        }
        remotePublicKey = nextRemoteKey
        try deriveKeyIfNeeded()
    }

    func encryptChunk(buffer: Data, transferID: String?, chunkIndex: Int) throws -> Data {
        guard chunkIndex > 0 else { throw SecureChannelError.invalidChunkIndex }
        guard let key = aesKey else { throw SecureChannelError.handshakeNotReady }
        let nonceData = Data((0..<secureChannelIVBytes).map { _ in UInt8.random(in: 0...255) })
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let sealed = try AES.GCM.seal(buffer, using: key, nonce: nonce, authenticating: buildAAD(transferID: transferID, chunkIndex: chunkIndex))
        let ciphertext = sealed.ciphertext + sealed.tag

        var data = Data()
        data.append(secureChannelFrameVersion)
        var bigEndianIndex = UInt32(chunkIndex).bigEndian
        withUnsafeBytes(of: &bigEndianIndex) { data.append(contentsOf: $0) }
        data.append(nonceData)
        data.append(ciphertext)
        return data
    }

    func decryptChunk(buffer: Data, transferID: String?, expectedChunkIndex: Int? = nil) throws -> DecryptedChunk {
        guard buffer.count > secureChannelHeaderBytes else { throw SecureChannelError.invalidFrame }
        guard buffer.first == secureChannelFrameVersion else { throw SecureChannelError.invalidFrame }
        guard let key = aesKey else { throw SecureChannelError.handshakeNotReady }

        let chunkIndexData = buffer.subdata(in: 1..<5)
        let chunkIndex = chunkIndexData.withUnsafeBytes { rawBuffer in
            Int(UInt32(bigEndian: rawBuffer.load(as: UInt32.self)))
        }
        guard chunkIndex > 0 else { throw SecureChannelError.invalidChunkIndex }
        if let expectedChunkIndex, expectedChunkIndex > 0, chunkIndex != expectedChunkIndex {
            throw SecureChannelError.invalidChunkIndex
        }

        let nonceData = buffer.subdata(in: 5..<(5 + secureChannelIVBytes))
        let ciphertextAndTag = buffer.subdata(in: (5 + secureChannelIVBytes)..<buffer.count)
        let ciphertext = ciphertextAndTag.prefix(ciphertextAndTag.count - 16)
        let tag = ciphertextAndTag.suffix(16)
        let nonce = try AES.GCM.Nonce(data: nonceData)
        let sealed = try AES.GCM.SealedBox(nonce: nonce, ciphertext: ciphertext, tag: tag)
        let plain = try AES.GCM.open(sealed, using: key, authenticating: buildAAD(transferID: transferID, chunkIndex: chunkIndex))
        return DecryptedChunk(chunkIndex: chunkIndex, bytes: plain)
    }

    private func ensureLocalKeyPair() {
        guard localPrivateKey == nil || localPublicKey == nil else { return }
        let privateKey = P256.KeyAgreement.PrivateKey()
        localPrivateKey = privateKey
        localPublicKey = privateKey.publicKey.x963Representation
    }

    private func deriveKeyIfNeeded() throws {
        guard aesKey == nil, let localPrivateKey, let remotePublicKey else { return }
        let remoteKey = try P256.KeyAgreement.PublicKey(x963Representation: remotePublicKey)
        let sharedSecret = try localPrivateKey.sharedSecretFromKeyAgreement(with: remoteKey)
        let salt = deriveSalt(local: localPublicKey ?? Data(), remote: remotePublicKey)
        aesKey = sharedSecret.hkdfDerivedSymmetricKey(
            using: SHA256.self,
            salt: salt,
            sharedInfo: Data("p2p-transfer/file-chunk-encryption".utf8),
            outputByteCount: 32
        )
    }

    private func deriveSalt(local: Data, remote: Data) -> Data {
        let ordered = local.lexicographicallyPrecedes(remote) ? [local, remote] : [remote, local]
        let digest = SHA256.hash(data: ordered[0] + ordered[1])
        return Data(digest)
    }

    private func buildAAD(transferID: String?, chunkIndex: Int) -> Data {
        Data("\(transferID ?? ""):\(chunkIndex)".utf8)
    }
}
