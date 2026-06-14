import Foundation

enum TransferControlJSONCodec {
    static func encodeHelloPayload(_ payload: HelloPayload) throws -> String {
        try encode(payload)
    }

    static func encodeManifestPayload(_ payload: FileManifestPayload) throws -> String {
        try encode(payload)
    }

    static func encodeResumeRequestPayload(_ payload: FileResumeRequestPayload) throws -> String {
        try encode(payload)
    }

    static func encodeResumeAckPayload(_ payload: FileResumeAckPayload) throws -> String {
        try encode(payload)
    }

    static func encodeFileCompletePayload(_ payload: FileCompletePayload) throws -> String {
        try encode(payload)
    }

    static func encodeFileErrorPayload(_ payload: FileErrorPayload) throws -> String {
        try encode(payload)
    }

    static func encodeFileListRequestPayload(_ payload: FileListRequestPayload) throws -> String {
        try encode(payload)
    }

    static func encodeFileListResponsePayload(_ payload: FileListResponsePayload) throws -> String {
        try encode(payload)
    }

    static func encodeFilePullRequestPayload(_ payload: FilePullRequestPayload) throws -> String {
        try encode(payload)
    }

    static func encodeFilePullResponsePayload(_ payload: FilePullResponsePayload) throws -> String {
        try encode(payload)
    }

    static func decodeMessage(_ rawMessage: String) throws -> TransferControlMessage {
        let object = try jsonObject(from: rawMessage)
        let kindRawValue = object["kind"] as? String ?? ""
        guard let kind = TransferControlKind(rawValue: kindRawValue) else {
            return .unknown(kindRawValue)
        }
        switch kind {
        case .hello:
            return .hello(try decodePayload(HelloPayload.self, from: object))
        case .fileManifest:
            return .fileManifest(try decodePayload(FileManifestPayload.self, from: object))
        case .fileResumeRequest:
            return .fileResumeRequest(try decodePayload(FileResumeRequestPayload.self, from: object))
        case .fileResumeAck:
            return .fileResumeAck(try decodePayload(FileResumeAckPayload.self, from: object))
        case .fileComplete:
            return .fileComplete(try decodePayload(FileCompletePayload.self, from: object))
        case .fileError:
            return .fileError(try decodePayload(FileErrorPayload.self, from: object))
        case .fileListRequest:
            return .fileListRequest(try decodePayload(FileListRequestPayload.self, from: object))
        case .fileListResponse:
            return .fileListResponse(try decodePayload(FileListResponsePayload.self, from: object))
        case .filePullRequest:
            return .filePullRequest(try decodePayload(FilePullRequestPayload.self, from: object))
        case .filePullResponse:
            return .filePullResponse(try decodePayload(FilePullResponsePayload.self, from: object))
        }
    }

    private static func encode<Payload: Encodable>(_ payload: Payload) throws -> String {
        let data = try JSONEncoder().encode(payload)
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
