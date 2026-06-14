import Foundation

struct SignalServiceEndpoints: Equatable {
    let health: String
    let version: String
    let iceConfig: String
}

enum SignalEndpointResolver {
    static func deriveEndpoints(signalURL: String) throws -> SignalServiceEndpoints {
        SignalServiceEndpoints(
            health: try deriveSignalHTTPEndpoint(signalURL: signalURL, endpointPath: "/health"),
            version: try deriveSignalHTTPEndpoint(signalURL: signalURL, endpointPath: "/version"),
            iceConfig: try deriveSignalHTTPEndpoint(signalURL: signalURL, endpointPath: "/ice-config")
        )
    }

    static func deriveSignalHTTPEndpoint(signalURL: String, endpointPath: String) throws -> String {
        let normalizedSignalURL = ProtocolFormats.normalizeSignalURL(signalURL)
        guard !normalizedSignalURL.isEmpty, let components = URLComponents(string: normalizedSignalURL) else {
            throw ProtocolFormats.ProtocolError.invalidSignalURL
        }
        let scheme = components.scheme?.lowercased() == "wss" ? "https" : "http"
        let path = joinPath(basePath: deriveBasePath(components.path), endpointPath: endpointPath)
        let host = components.host ?? "127.0.0.1"
        let port = components.port.map { ":\($0)" } ?? ""
        return "\(scheme)://\(host)\(port)\(path)"
    }

    private static func deriveBasePath(_ pathname: String) -> String {
        let normalizedPath = trimTrailingSlash(pathname)
        if normalizedPath.isEmpty || normalizedPath == "/" {
            return ""
        }
        if normalizedPath.hasSuffix("/ws") {
            return String(normalizedPath.dropLast(3))
        }
        return normalizedPath
    }

    private static func joinPath(basePath: String, endpointPath: String) -> String {
        let normalizedBasePath = trimTrailingSlash(basePath)
        let normalizedEndpointPath = "/" + endpointPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if normalizedBasePath.isEmpty || normalizedBasePath == "/" {
            return normalizedEndpointPath
        }
        return normalizedBasePath + normalizedEndpointPath
    }

    private static func trimTrailingSlash(_ value: String) -> String {
        guard value.count > 1, value.hasSuffix("/") else { return value }
        return String(value.dropLast())
    }
}
