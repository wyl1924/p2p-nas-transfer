import Foundation

enum SignalJSONCodec {
    static func encodeCreateRoom(_ payload: CreateRoomPayload) throws -> String {
        try encodeEnvelope(type: .createRoom, payload: payload)
    }

    static func encodeJoinRoom(_ payload: JoinRoomPayload) throws -> String {
        try encodeEnvelope(type: .joinRoom, payload: payload)
    }

    static func encodeOffer(_ payload: SessionDescriptionPayload) throws -> String {
        try encodeEnvelope(type: .offer, payload: payload)
    }

    static func encodeAnswer(_ payload: SessionDescriptionPayload) throws -> String {
        try encodeEnvelope(type: .answer, payload: payload)
    }

    static func encodeIceCandidate(_ payload: IceCandidatePayload) throws -> String {
        try encodeEnvelope(type: .iceCandidate, payload: payload)
    }

    static func encodePing(sentAt: Int64 = ProtocolFormats.nowMs()) throws -> String {
        try encodeEnvelope(type: .ping, payload: ["sentAt": sentAt])
    }

    static func decodeServerEvent(_ rawMessage: String) throws -> SignalServerEvent {
        let object = try jsonObject(from: rawMessage)
        let typeRawValue = object["type"] as? String ?? ""
        guard let type = MessageType(rawValue: typeRawValue) else {
            return .unknown(typeRawValue)
        }
        let payloadObject = object["payload"] ?? [:]
        switch type {
        case .roomCreated:
            return .roomCreated(try decodePayload(RoomCreatedPayload.self, from: payloadObject))
        case .roomJoined:
            return .roomJoined(try decodePayload(RoomJoinedPayload.self, from: payloadObject))
        case .peerJoined:
            return .peerJoined(try decodePayload(PeerJoinedPayload.self, from: payloadObject))
        case .offer:
            return .offer(try decodePayload(SessionDescriptionPayload.self, from: payloadObject))
        case .answer:
            return .answer(try decodePayload(SessionDescriptionPayload.self, from: payloadObject))
        case .iceCandidate:
            return .iceCandidate(try decodePayload(IceCandidatePayload.self, from: payloadObject))
        case .peerLeft:
            return .peerLeft(try decodePayload(PeerLeftPayload.self, from: payloadObject))
        case .pong:
            if let payload = payloadObject as? [String: Any], let status = payload["status"] as? String {
                return .pong(status.isEmpty ? "ok" : status)
            }
            return .pong("ok")
        case .error:
            return .error(try decodePayload(ErrorPayload.self, from: payloadObject))
        case .createRoom, .joinRoom, .ping:
            return .unknown(typeRawValue)
        }
    }

    private static func encodeEnvelope<Payload: Encodable>(type: MessageType, payload: Payload) throws -> String {
        let data = try JSONEncoder().encode(SignalEnvelope(type: type, payload: payload))
        return String(decoding: data, as: UTF8.self)
    }

    private static func jsonObject(from rawMessage: String) throws -> [String: Any] {
        let data = Data(rawMessage.utf8)
        guard let object = try JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            throw DecodingError.dataCorrupted(.init(codingPath: [], debugDescription: "Expected a top-level object"))
        }
        return object
    }

    private static func decodePayload<T: Decodable>(_ type: T.Type, from object: Any) throws -> T {
        let data = try JSONSerialization.data(withJSONObject: object)
        return try JSONDecoder().decode(T.self, from: data)
    }
}
