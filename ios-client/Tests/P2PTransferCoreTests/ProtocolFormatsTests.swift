import Testing
@testable import P2PTransferCore

struct ProtocolFormatsTests {
    @Test
    func invitePayloadRoundTripsBetweenCreateAndParse() throws {
        let payload = try ProtocolFormats.createRoomInvitePayload(roomID: "123456", signalURL: "ws://example.com/ws")
        let parsed = try ProtocolFormats.parseRoomInvitePayload(payload)
        #expect(parsed.roomID == "123456")
        #expect(parsed.signalURL == "ws://example.com/ws")
    }

    @Test
    func transferRelativePathsNormalizeIntoPortablePaths() {
        #expect(ProtocolFormats.normalizeTransferRelativePath("./docs\\report.pdf", fallbackName: "report.pdf") == "docs/report.pdf")
        #expect(ProtocolFormats.normalizeTransferRelativePath(nil, fallbackName: "photo.jpg") == "photo.jpg")
    }

    @Test
    func discoveryAnnouncementRoundTripsWithSharedWireKeys() throws {
        let announcement = try ProtocolFormats.createDiscoveryAnnouncement(
            peerID: "peer-1",
            deviceName: "iPhone",
            signalPort: 41236,
            pairingToken: "token-123",
            pairingCode: "0042",
            expiresAt: 88_000,
            announcedAt: 77_000
        )

        let encoded = try ProtocolFormats.encodeDiscoveryAnnouncement(announcement)
        let parsed = try ProtocolFormats.parseDiscoveryAnnouncement(encoded)

        #expect(parsed.peerID == "peer-1")
        #expect(parsed.deviceName == "iPhone")
        #expect(parsed.signalPort == 41236)
        #expect(parsed.pairingToken == "token-123")
        #expect(parsed.pairingCode == "0042")
        #expect(parsed.expiresAt == 88_000)
        #expect(parsed.announcedAt == 77_000)
    }
}
