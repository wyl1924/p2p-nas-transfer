import Foundation

struct SignalProbeIceConfig: Equatable {
    var ok: Bool = false
    var status: Int = 0
    var iceServers: [IceServer] = []
    var stunURLs: [String] = []
    var error: String = ""
}

struct SignalProbeEndpoints: Equatable {
    var health: String = ""
    var version: String = ""
    var iceConfig: String = ""
}

struct SignalProbeHealthStatus: Equatable {
    var ok: Bool = false
    var status: Int = 0
    var statusText: String = ""
    var error: String = ""
}

struct SignalProbeVersionStatus: Equatable {
    var ok: Bool = false
    var status: Int = 0
    var version: String = ""
    var error: String = ""
}

struct SignalProbeSnapshot: Equatable {
    var checking: Bool = false
    var checkedAt: Int64 = 0
    var checkedSignalURL: String = ""
    var reachable: Bool = false
    var endpoints: SignalProbeEndpoints = .init()
    var health: SignalProbeHealthStatus = .init()
    var version: SignalProbeVersionStatus = .init()
    var iceConfig: SignalProbeIceConfig = .init()
}

struct SignalProbeHTTPResponse: Equatable {
    let status: Int
    let body: String

    var ok: Bool { (200...299).contains(status) }
}

enum SignalProbeService {
    static func probe(
        signalURL: String,
        timeoutMs: Int = 5_000,
        httpGet: @escaping (_ url: String, _ timeoutMs: Int) async throws -> SignalProbeHTTPResponse = defaultHTTPGet
    ) async throws -> SignalProbeSnapshot {
        precondition(timeoutMs > 0, "timeoutMs must be positive")
        let normalizedSignalURL = ProtocolFormats.normalizeSignalURL(signalURL)
        guard !normalizedSignalURL.isEmpty else {
            throw ProtocolFormats.ProtocolError.invalidSignalURL
        }
        let endpoints = try SignalEndpointResolver.deriveEndpoints(signalURL: normalizedSignalURL)
        async let health = probeJSONEndpoint(endpoints.health, timeoutMs: timeoutMs, httpGet: httpGet)
        async let version = probeJSONEndpoint(endpoints.version, timeoutMs: timeoutMs, httpGet: httpGet)
        async let iceConfig = probeJSONEndpoint(endpoints.iceConfig, timeoutMs: timeoutMs, httpGet: httpGet)
        let healthResult = await health
        let versionResult = await version
        let iceConfigResult = await iceConfig
        let parsedIceConfig = parseIceConfig(iceConfigResult.payload)
        let stunURLs = flattenStunURLs(parsedIceConfig.iceServers)

        return SignalProbeSnapshot(
            checkedAt: ProtocolFormats.nowMs(),
            checkedSignalURL: normalizedSignalURL,
            reachable: healthResult.ok || versionResult.ok || iceConfigResult.ok,
            endpoints: SignalProbeEndpoints(
                health: endpoints.health,
                version: endpoints.version,
                iceConfig: endpoints.iceConfig
            ),
            health: SignalProbeHealthStatus(
                ok: healthResult.ok,
                status: healthResult.status,
                statusText: healthResult.ok ? (healthResult.payload?["status"] as? String ?? "ok") : "",
                error: healthResult.error
            ),
            version: SignalProbeVersionStatus(
                ok: versionResult.ok,
                status: versionResult.status,
                version: versionResult.ok ? (versionResult.payload?["version"] as? String ?? "unknown") : "",
                error: versionResult.error
            ),
            iceConfig: SignalProbeIceConfig(
                ok: iceConfigResult.ok,
                status: iceConfigResult.status,
                iceServers: parsedIceConfig.iceServers,
                stunURLs: stunURLs,
                error: iceConfigResult.error
            )
        )
    }

    static func parseIceConfig(_ payload: [String: Any]?) -> IceConfigResponse {
        guard let payload, let rawServers = payload["iceServers"] as? [[String: Any]] else {
            return IceConfigResponse(iceServers: [])
        }
        let iceServers = rawServers.map { server -> IceServer in
            let rawURLs = server["urls"]
            if let string = rawURLs as? String {
                return IceServer(urls: [string])
            }
            if let array = rawURLs as? [String] {
                return IceServer(urls: array)
            }
            return IceServer(urls: [])
        }
        return IceConfigResponse(iceServers: iceServers)
    }

    static func flattenStunURLs(_ iceServers: [IceServer]) -> [String] {
        Array(Set(iceServers.flatMap(\.urls).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty })).sorted()
    }

    private static func probeJSONEndpoint(
        _ url: String,
        timeoutMs: Int,
        httpGet: @escaping (_ url: String, _ timeoutMs: Int) async throws -> SignalProbeHTTPResponse
    ) async -> JSONEndpointProbeResult {
        do {
            let response = try await httpGet(url, timeoutMs)
            let payload = parseJSONSafely(response.body)
            if !response.ok {
                return JSONEndpointProbeResult(
                    ok: false,
                    status: response.status,
                    error: (payload?["message"] as? String) ?? "HTTP \(response.status)",
                    payload: payload
                )
            }
            return JSONEndpointProbeResult(ok: true, status: response.status, error: "", payload: payload ?? [:])
        } catch {
            return JSONEndpointProbeResult(ok: false, status: 0, error: error.localizedDescription, payload: nil)
        }
    }

    private static func parseJSONSafely(_ body: String) -> [String: Any]? {
        let normalized = body.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty, let data = normalized.data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    private static func defaultHTTPGet(url: String, timeoutMs: Int) async throws -> SignalProbeHTTPResponse {
        var request = URLRequest(url: URL(string: url)!)
        request.timeoutInterval = TimeInterval(timeoutMs) / 1_000
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await URLSession.shared.data(for: request)
        let httpResponse = response as? HTTPURLResponse
        return SignalProbeHTTPResponse(
            status: httpResponse?.statusCode ?? 0,
            body: String(decoding: data, as: UTF8.self)
        )
    }

    private struct JSONEndpointProbeResult {
        let ok: Bool
        let status: Int
        let error: String
        let payload: [String: Any]?
    }
}
