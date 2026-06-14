import Testing
@testable import P2PTransferCore

struct TransferControlJSONCodecTests {
    @Test
    func decodeRemoteDirectoryResponsePreservesEntries() throws {
        let rawMessage = """
        {
          "kind": "file_list_response",
          "requestId": "dir-1",
          "directoryPath": "videos",
          "shareName": "Movies",
          "entries": [
            {
              "name": "trailers",
              "relativePath": "videos/trailers",
              "entryType": "directory",
              "size": 0,
              "mimeType": "",
              "modifiedAt": 42
            },
            {
              "name": "demo.mp4",
              "relativePath": "videos/demo.mp4",
              "entryType": "file",
              "size": 2048,
              "mimeType": "video/mp4",
              "modifiedAt": 84
            }
          ],
          "error": ""
        }
        """

        let message = try TransferControlJSONCodec.decodeMessage(rawMessage)
        guard case .fileListResponse(let payload) = message else {
            Issue.record("Expected fileListResponse payload")
            return
        }

        #expect(payload.requestID == "dir-1")
        #expect(payload.shareName == "Movies")
        #expect(payload.entries.count == 2)
        #expect(payload.entries[0].entryType == "directory")
        #expect(payload.entries[1].mimeType == "video/mp4")
    }
}
