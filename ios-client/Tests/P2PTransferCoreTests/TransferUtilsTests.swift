import Foundation
import Testing
@testable import P2PTransferCore

struct TransferUtilsTests {
    @Test
    func mergeChunksReassemblesOriginalPayload() {
        let merged = TransferUtils.mergeChunks([
            Data("hello ".utf8),
            Data("p2p ".utf8),
            Data("world".utf8)
        ], expectedSize: 15)
        #expect(String(decoding: merged, as: UTF8.self) == "hello p2p world")
    }

    @Test
    func createOutgoingTransferComputesMetadataAndHash() {
        let transfer = TransferUtils.createOutgoingTransfer(
            name: "demo.txt",
            data: Data("p2p file transfer".utf8),
            relativePath: "docs/demo.txt",
            mimeType: "text/plain"
        )
        #expect(transfer.name == "demo.txt")
        #expect(transfer.relativePath == "docs/demo.txt")
        #expect(transfer.mimeType == "text/plain")
        #expect(transfer.totalChunks == 1)
        #expect(transfer.sha256.count == 64)
    }
}
