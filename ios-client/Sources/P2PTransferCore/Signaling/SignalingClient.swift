import Foundation

protocol SignalingClientListener: AnyObject {
    func signalingClientDidOpen()
    func signalingClientDidClose(code: Int, reason: String)
    func signalingClientDidReceive(event: SignalServerEvent)
    func signalingClientDidFail(message: String, error: Error?)
}

final class SignalingClient: NSObject {
    weak var listener: SignalingClientListener?

    private lazy var session: URLSession = {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 0
        configuration.timeoutIntervalForResource = 0
        return URLSession(configuration: configuration, delegate: self, delegateQueue: nil)
    }()

    private var task: URLSessionWebSocketTask?
    private var currentURL: String = ""
    private var connected = false
    private var openContinuation: CheckedContinuation<Void, Error>?

    func connect(url: String, timeoutMs: Int = 10_000) async throws {
        if connected, currentURL == url, task != nil {
            return
        }
        disconnect()
        guard let websocketURL = URL(string: url) else {
            throw ProtocolFormats.ProtocolError.invalidSignalURL
        }
        let task = session.webSocketTask(with: websocketURL)
        self.task = task
        self.currentURL = url
        task.resume()
        try await withThrowingTaskGroup(of: Void.self) { group in
            group.addTask {
                try await withCheckedThrowingContinuation { continuation in
                    self.openContinuation = continuation
                }
            }
            group.addTask {
                try await Task.sleep(nanoseconds: UInt64(timeoutMs) * 1_000_000)
                throw SignalingClientError.connectionTimeout
            }
            let _: Void? = try await group.next()
            group.cancelAll()
        }
        receiveNextMessage()
    }

    func disconnect() {
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        connected = false
        currentURL = ""
    }

    func isConnected() -> Bool { connected }

    func url() -> String { currentURL }

    func createRoom(payload: CreateRoomPayload = .init(deviceName: nil)) throws {
        try sendRaw(SignalJSONCodec.encodeCreateRoom(payload))
    }

    func joinRoom(roomID: String) throws {
        try sendRaw(SignalJSONCodec.encodeJoinRoom(JoinRoomPayload(roomID: roomID)))
    }

    func sendOffer(_ payload: SessionDescriptionPayload) throws {
        try sendRaw(SignalJSONCodec.encodeOffer(payload))
    }

    func sendAnswer(_ payload: SessionDescriptionPayload) throws {
        try sendRaw(SignalJSONCodec.encodeAnswer(payload))
    }

    func sendIceCandidate(_ payload: IceCandidatePayload) throws {
        try sendRaw(SignalJSONCodec.encodeIceCandidate(payload))
    }

    func sendPing() throws {
        try sendRaw(SignalJSONCodec.encodePing())
    }

    private func sendRaw(_ message: String) throws {
        guard connected, let task else {
            throw SignalingClientError.connectionClosed
        }
        task.send(.string(message)) { error in
            if let error {
                self.listener?.signalingClientDidFail(message: error.localizedDescription, error: error)
            }
        }
    }

    private func receiveNextMessage() {
        task?.receive { result in
            switch result {
            case .failure(let error):
                self.connected = false
                self.listener?.signalingClientDidFail(message: error.localizedDescription, error: error)
            case .success(let message):
                switch message {
                case .string(let rawMessage):
                    do {
                        let event = try SignalJSONCodec.decodeServerEvent(rawMessage)
                        self.listener?.signalingClientDidReceive(event: event)
                    } catch {
                        self.listener?.signalingClientDidFail(message: error.localizedDescription, error: error)
                    }
                case .data(let data):
                    if let rawMessage = String(data: data, encoding: .utf8) {
                        do {
                            let event = try SignalJSONCodec.decodeServerEvent(rawMessage)
                            self.listener?.signalingClientDidReceive(event: event)
                        } catch {
                            self.listener?.signalingClientDidFail(message: error.localizedDescription, error: error)
                        }
                    }
                @unknown default:
                    break
                }
                self.receiveNextMessage()
            }
        }
    }
}

extension SignalingClient: URLSessionWebSocketDelegate {
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        connected = true
        openContinuation?.resume()
        openContinuation = nil
        listener?.signalingClientDidOpen()
    }

    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        connected = false
        let reasonText = reason.flatMap { String(data: $0, encoding: .utf8) } ?? ""
        listener?.signalingClientDidClose(code: Int(closeCode.rawValue), reason: reasonText)
    }
}

enum SignalingClientError: Error, LocalizedError {
    case connectionTimeout
    case connectionClosed

    var errorDescription: String? {
        switch self {
        case .connectionTimeout:
            "timed out connecting to signaling server"
        case .connectionClosed:
            "signaling connection is not open"
        }
    }
}
