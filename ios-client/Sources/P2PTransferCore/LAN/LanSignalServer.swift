import Foundation
import Network

final class LanSignalServer {
    typealias OfferHandler = @Sendable (LanOfferRequest) async throws -> SessionDescriptionPayload

    var offerHandler: OfferHandler?

    private let queue = DispatchQueue(label: "p2p.transfer.ios.lan.signal")
    private var listener: NWListener?
    private var receiverSession: LanPairingSession?
    private var isBusy = false
    private var port: Int?

    func start() throws -> Int {
        if let port {
            return port
        }

        let listener = try NWListener(using: .tcp, on: .any)
        let semaphore = DispatchSemaphore(value: 0)
        var readyError: Error?

        listener.stateUpdateHandler = { [weak self] state in
            switch state {
            case .ready:
                self?.port = listener.port.map { Int($0.rawValue) }
                semaphore.signal()
            case .failed(let error):
                readyError = error
                semaphore.signal()
            default:
                break
            }
        }
        listener.newConnectionHandler = { [weak self] connection in
            self?.handle(connection: connection)
        }
        listener.start(queue: queue)

        semaphore.wait()
        if let readyError {
            throw readyError
        }

        self.listener = listener
        return self.port ?? 0
    }

    func stop() {
        queue.sync {
            listener?.cancel()
            listener = nil
            receiverSession = nil
            isBusy = false
            port = nil
        }
    }

    func setReceiverSession(_ session: LanPairingSession?) {
        queue.sync {
            receiverSession = session
        }
    }

    func currentPort() -> Int? {
        queue.sync { port }
    }

    private func handle(connection: NWConnection) {
        connection.start(queue: queue)
        receiveRequest(on: connection)
    }

    private func receiveRequest(on connection: NWConnection) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [weak self] data, _, isComplete, error in
            guard let self else { return }
            if let error {
                self.respond(on: connection, statusCode: 500, body: [
                    "error": "internal_error",
                    "message": error.localizedDescription
                ])
                return
            }

            let requestData = data ?? Data()
            if requestData.isEmpty && isComplete {
                connection.cancel()
                return
            }

            do {
                let request = try self.parseRequest(requestData, remoteAddress: self.describe(endpoint: connection.endpoint))
                self.route(request: request, on: connection)
            } catch {
                self.respond(on: connection, statusCode: 400, body: [
                    "error": "invalid_request",
                    "message": error.localizedDescription
                ])
            }
        }
    }

    private func route(request: HTTPRequest, on connection: NWConnection) {
        if request.method == "OPTIONS" {
            respond(on: connection, statusCode: 204, rawBody: "")
            return
        }

        if request.method == "GET", request.path == "/health" {
            respond(on: connection, statusCode: 200, body: ["status": "ok"])
            return
        }

        guard request.method == "POST", request.path == "/pair/offer" else {
            respond(on: connection, statusCode: 404, body: ["error": "not_found"])
            return
        }

        guard let session = receiverSession else {
            respond(on: connection, statusCode: 503, body: [
                "error": "receiver_inactive",
                "message": "当前设备未开启局域网接收。"
            ])
            return
        }

        if ProtocolFormats.isLanPairingSessionExpired(expiresAt: session.expiresAt) {
            respond(on: connection, statusCode: 410, body: [
                "error": "pairing_expired",
                "message": "当前局域网配对口令已过期，请等待对端刷新后重试。"
            ])
            return
        }

        if request.query["token"] != session.pairingToken {
            respond(on: connection, statusCode: 403, body: [
                "error": "invalid_pairing_token",
                "message": "当前局域网配对令牌无效，请从附近设备列表重新发起连接。"
            ])
            return
        }

        if request.query["code"] != session.pairingCode {
            respond(on: connection, statusCode: 403, body: [
                "error": "invalid_pairing_code",
                "message": "局域网配对码已变化，请重新选择对端设备。"
            ])
            return
        }

        if isBusy {
            respond(on: connection, statusCode: 409, body: [
                "error": "receiver_busy",
                "message": "当前设备正在处理另一条局域网连接，请稍后再试。"
            ])
            return
        }

        guard let payload = try? JSONSerialization.jsonObject(with: request.body) as? [String: Any] else {
            respond(on: connection, statusCode: 400, body: ["error": "invalid_offer_payload"])
            return
        }

        let requestID = String(describing: payload["requestId"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let type = String(describing: payload["type"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let sdp = String(describing: payload["sdp"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !requestID.isEmpty, type == "offer", !sdp.isEmpty else {
            respond(on: connection, statusCode: 400, body: ["error": "invalid_offer_payload"])
            return
        }

        let remoteAddress = request.remoteAddress
        let offerRequest = LanOfferRequest(
            requestID: requestID,
            offer: LanOfferPayload(
                requestID: requestID,
                type: type,
                sdp: sdp,
                fromPeerID: String(describing: payload["fromPeerId"] ?? ""),
                fromDeviceName: String(describing: payload["fromDeviceName"] ?? "")
            ),
            remoteAddress: remoteAddress
        )

        isBusy = true
        Task { [weak self] in
            guard let self else { return }
            defer {
                self.queue.async {
                    self.isBusy = false
                }
            }

            do {
                guard let handler = self.offerHandler else {
                    self.respond(on: connection, statusCode: 503, body: [
                        "error": "receiver_inactive",
                        "message": "当前设备未开启局域网接收。"
                    ])
                    return
                }
                let answer = try await handler(offerRequest)
                self.respond(on: connection, statusCode: 200, body: [
                    "type": "answer",
                    "sdp": answer.sdp
                ])
            } catch {
                self.respond(on: connection, statusCode: 504, body: [
                    "error": "timeout",
                    "message": error.localizedDescription
                ])
            }
        }
    }

    private func respond(on connection: NWConnection, statusCode: Int, body: [String: Any]) {
        let data = (try? JSONSerialization.data(withJSONObject: body)) ?? Data()
        respond(on: connection, statusCode: statusCode, data: data)
    }

    private func respond(on connection: NWConnection, statusCode: Int, rawBody: String) {
        respond(on: connection, statusCode: statusCode, data: Data(rawBody.utf8))
    }

    private func respond(on connection: NWConnection, statusCode: Int, data: Data) {
        let headers = """
        HTTP/1.1 \(statusCode) \(reasonPhrase(for: statusCode))\r
        Content-Type: application/json; charset=utf-8\r
        Access-Control-Allow-Origin: *\r
        Access-Control-Allow-Headers: Content-Type\r
        Access-Control-Allow-Methods: GET, POST, OPTIONS\r
        Content-Length: \(data.count)\r
        Connection: close\r
        \r
        """
        var response = Data(headers.utf8)
        response.append(data)
        connection.send(content: response, completion: .contentProcessed { _ in
            connection.cancel()
        })
    }

    private func parseRequest(_ data: Data, remoteAddress: String) throws -> HTTPRequest {
        let requestText = String(decoding: data, as: UTF8.self)
        guard let separatorRange = requestText.range(of: "\r\n\r\n") else {
            throw NSError(domain: "LanSignalServer", code: 1)
        }
        let headerText = String(requestText[..<separatorRange.lowerBound])
        let bodyText = String(requestText[separatorRange.upperBound...])
        let headerLines = headerText.components(separatedBy: "\r\n")
        let requestLine = headerLines.first ?? ""
        let method = requestLine.components(separatedBy: " ").first ?? ""
        let rawPath = requestLine.components(separatedBy: " ").dropFirst().first ?? "/"
        let path = rawPath.components(separatedBy: "?").first ?? rawPath
        let query = parseQuery(rawPath.components(separatedBy: "?").dropFirst().joined(separator: "?"))
        return HTTPRequest(
            method: method.uppercased(),
            path: path,
            query: query,
            body: Data(bodyText.utf8),
            remoteAddress: remoteAddress
        )
    }

    private func parseQuery(_ rawQuery: String) -> [String: String] {
        guard !rawQuery.isEmpty else { return [:] }
        return rawQuery
            .split(separator: "&")
            .reduce(into: [String: String]()) { partialResult, item in
                let parts = item.split(separator: "=", maxSplits: 1).map(String.init)
                guard let key = parts.first, !key.isEmpty else { return }
                let value = parts.count > 1 ? parts[1] : ""
                partialResult[key.removingPercentEncoding ?? key] = value.removingPercentEncoding ?? value
            }
    }

    private func describe(endpoint: NWEndpoint) -> String {
        switch endpoint {
        case .hostPort(let host, _):
            return host.debugDescription.replacingOccurrences(of: "\"", with: "")
        default:
            return ""
        }
    }

    private func reasonPhrase(for statusCode: Int) -> String {
        switch statusCode {
        case 200: return "OK"
        case 204: return "No Content"
        case 400: return "Bad Request"
        case 403: return "Forbidden"
        case 404: return "Not Found"
        case 409: return "Conflict"
        case 410: return "Gone"
        case 503: return "Service Unavailable"
        case 504: return "Gateway Timeout"
        default: return "Error"
        }
    }

    private struct HTTPRequest {
        let method: String
        let path: String
        let query: [String: String]
        let body: Data
        let remoteAddress: String
    }
}
