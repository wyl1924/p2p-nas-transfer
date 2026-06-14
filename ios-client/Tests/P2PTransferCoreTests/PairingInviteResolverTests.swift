import Testing
@testable import P2PTransferCore

struct PairingInviteResolverTests {
    @Test
    func resolveInvitePayloadRestoresRoomAndSignalURL() throws {
        let target = try PairingInviteResolver.resolve(
            rawValue: "p2p://join?room=654321&signal=ws%3A%2F%2Fexample.com%2Fws",
            currentSignalURL: "ws://fallback/ws"
        )
        #expect(target.roomID == "654321")
        #expect(target.signalURL == "ws://example.com/ws")
        #expect(target.inviteMode)
    }
}
