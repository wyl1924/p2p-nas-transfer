import Testing
@testable import P2PTransferCore

struct SignalJSONCodecTests {
    @Test
    func encodeCreateRoomIncludesWireType() throws {
        let json = try SignalJSONCodec.encodeCreateRoom(CreateRoomPayload(deviceName: "iPhone Test"))
        #expect(json.contains("create_room"))
        #expect(json.contains("iPhone Test"))
    }

    @Test
    func decodeRoomCreatedParsesIceServers() throws {
        let event = try SignalJSONCodec.decodeServerEvent(
            """
            {
              "type": "room_created",
              "payload": {
                "roomId": "123456",
                "clientId": "client-a",
                "expiresAt": 1000,
                "iceServers": [
                  { "urls": ["stun:stun.l.google.com:19302"] }
                ]
              }
            }
            """
        )
        guard case .roomCreated(let payload) = event else {
            Issue.record("expected roomCreated event")
            return
        }
        #expect(payload.roomID == "123456")
        #expect(payload.clientID == "client-a")
        #expect(payload.iceServers.count == 1)
    }
}
