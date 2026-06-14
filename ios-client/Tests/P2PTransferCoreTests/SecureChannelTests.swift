import Foundation
import Testing
@testable import P2PTransferCore

struct SecureChannelTests {
    @Test
    func secureChannelsDeriveSameSessionAndRoundTripEncryptedChunks() throws {
        let alice = SecureChannel()
        let bob = SecureChannel()
        let aliceHello = alice.createHelloPayload()
        let bobHello = bob.createHelloPayload()
        try alice.acceptHelloPayload(bobHello)
        try bob.acceptHelloPayload(aliceHello)
        #expect(alice.isReady())
        #expect(bob.isReady())
        let encrypted = try alice.encryptChunk(buffer: Data("hello p2p".utf8), transferID: "transfer-1", chunkIndex: 1)
        let decrypted = try bob.decryptChunk(buffer: encrypted, transferID: "transfer-1", expectedChunkIndex: 1)
        #expect(decrypted.chunkIndex == 1)
        #expect(String(decoding: decrypted.bytes, as: UTF8.self) == "hello p2p")
    }
}
