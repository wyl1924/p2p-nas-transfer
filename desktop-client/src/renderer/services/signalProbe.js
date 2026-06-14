import { normalizeSignalUrl } from "@p2p/shared-protocol";

function trimTrailingSlash(value) {
  if (!value) {
    return "";
  }

  return value.endsWith("/") ? value.slice(0, -1) : value;
}

function joinPath(basePath, endpointPath) {
  const normalizedBasePath = trimTrailingSlash(basePath || "");
  const normalizedEndpointPath = `/${String(endpointPath ?? "").replace(/^\/+/, "")}`;

  if (!normalizedBasePath || normalizedBasePath === "/") {
    return normalizedEndpointPath;
  }

  return `${normalizedBasePath}${normalizedEndpointPath}`;
}

function deriveBasePath(pathname) {
  const normalizedPath = trimTrailingSlash(pathname || "");

  if (!normalizedPath || normalizedPath === "/") {
    return "";
  }

  if (normalizedPath.endsWith("/ws")) {
    return normalizedPath.slice(0, -3);
  }

  return normalizedPath;
}

export function deriveSignalHttpEndpoint(signalUrl, endpointPath) {
  const normalizedSignalUrl = normalizeSignalUrl(signalUrl);
  if (!normalizedSignalUrl) {
    throw new Error("signalUrl is required");
  }

  const signalEndpoint = new URL(normalizedSignalUrl);
  signalEndpoint.protocol = signalEndpoint.protocol === "wss:" ? "https:" : "http:";
  signalEndpoint.pathname = joinPath(deriveBasePath(signalEndpoint.pathname), endpointPath);
  signalEndpoint.search = "";
  signalEndpoint.hash = "";

  return signalEndpoint.toString();
}

function withTimeout(promise, timeoutMs, timeoutMessage) {
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) {
    return promise;
  }

  return Promise.race([
    promise,
    new Promise((_, reject) => {
      setTimeout(() => {
        reject(new Error(timeoutMessage));
      }, timeoutMs);
    })
  ]);
}

async function probeJSONEndpoint(url, fetchImpl, timeoutMs) {
  try {
    const response = await withTimeout(fetchImpl(url), timeoutMs, `请求超时：${url}`);
    const text = await response.text();
    const payload = text ? JSON.parse(text) : {};

    if (!response.ok) {
      return {
        ok: false,
        status: response.status,
        error: payload?.message || `HTTP ${response.status}`
      };
    }

    return {
      ok: true,
      status: response.status,
      payload
    };
  } catch (error) {
    return {
      ok: false,
      status: 0,
      error: error.message || "请求失败"
    };
  }
}

function flattenStunUrls(iceServers = []) {
  const stunUrls = [];

  for (const server of iceServers) {
    for (const url of server?.urls ?? []) {
      if (typeof url === "string" && url.trim()) {
        stunUrls.push(url.trim());
      }
    }
  }

  return stunUrls;
}

export async function probeSignalServer(signalUrl, { fetchImpl = globalThis.fetch, timeoutMs = 5000 } = {}) {
  if (typeof fetchImpl !== "function") {
    throw new Error("fetch implementation is unavailable");
  }

  const endpoints = {
    health: deriveSignalHttpEndpoint(signalUrl, "/health"),
    version: deriveSignalHttpEndpoint(signalUrl, "/version"),
    iceConfig: deriveSignalHttpEndpoint(signalUrl, "/ice-config")
  };

  const [health, version, iceConfig] = await Promise.all([
    probeJSONEndpoint(endpoints.health, fetchImpl, timeoutMs),
    probeJSONEndpoint(endpoints.version, fetchImpl, timeoutMs),
    probeJSONEndpoint(endpoints.iceConfig, fetchImpl, timeoutMs)
  ]);

  const iceServers = iceConfig.ok ? iceConfig.payload?.iceServers ?? [] : [];

  return {
    checkedAt: Date.now(),
    reachable: health.ok || version.ok || iceConfig.ok,
    endpoints,
    health: {
      ...health,
      statusText: health.ok ? health.payload?.status || "ok" : ""
    },
    version: {
      ...version,
      version: version.ok ? version.payload?.version || "unknown" : ""
    },
    iceConfig: {
      ...iceConfig,
      iceServers,
      stunUrls: flattenStunUrls(iceServers)
    }
  };
}
