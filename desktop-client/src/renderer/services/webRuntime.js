import { isValidRoomCode, normalizeRoomCode, normalizeSignalUrl } from "@p2p/shared-protocol";

export function deriveSameOriginSignalUrl(locationObj = globalThis.window?.location) {
  if (!locationObj) {
    return "";
  }

  const protocol = String(locationObj.protocol ?? "").toLowerCase();
  const host = String(locationObj.host ?? "").trim();

  if (!host || (protocol !== "http:" && protocol !== "https:")) {
    return "";
  }

  const wsProtocol = protocol === "https:" ? "wss:" : "ws:";
  return `${wsProtocol}//${host}/ws`;
}

export function resolveWebSignalUrl({
  locationObj = globalThis.window?.location,
  envSignalUrl = ""
} = {}) {
  const configured = normalizeSignalUrl(envSignalUrl);
  if (configured) {
    return configured;
  }

  return deriveSameOriginSignalUrl(locationObj) || "ws://127.0.0.1:8080/ws";
}

export function buildWebRoomShareUrl({
  locationObj = globalThis.window?.location,
  roomId,
  signalUrl = "",
  defaultSignalUrl = ""
} = {}) {
  const normalizedRoomId = normalizeRoomCode(roomId);
  if (!isValidRoomCode(normalizedRoomId)) {
    return "";
  }

  const protocol = String(locationObj?.protocol ?? "").toLowerCase();
  const host = String(locationObj?.host ?? "").trim();
  if (!host || (protocol !== "http:" && protocol !== "https:")) {
    return "";
  }

  const pathname = locationObj?.pathname || "/";
  const shareUrl = new URL(pathname, `${protocol}//${host}`);
  shareUrl.searchParams.set("room", normalizedRoomId);

  const normalizedSignal = normalizeSignalUrl(signalUrl);
  const sameOriginSignal = normalizeSignalUrl(defaultSignalUrl || deriveSameOriginSignalUrl(locationObj));
  if (normalizedSignal && sameOriginSignal && normalizedSignal !== sameOriginSignal) {
    shareUrl.searchParams.set("signal", normalizedSignal);
  }

  return shareUrl.toString();
}

export function extractRoomJoinParamsFromLocation(locationObj = globalThis.window?.location) {
  const rawSearch = String(locationObj?.search ?? "");
  if (!rawSearch) {
    return {
      roomId: "",
      signalUrl: ""
    };
  }

  const params = new URLSearchParams(rawSearch);
  const roomId = normalizeRoomCode(params.get("room"));
  const signalUrl = normalizeSignalUrl(params.get("signal"));

  if (!isValidRoomCode(roomId)) {
    return {
      roomId: "",
      signalUrl: ""
    };
  }

  return {
    roomId,
    signalUrl
  };
}

export function isSecureCryptoContext({
  cryptoObj = globalThis.crypto,
  isSecureContext = globalThis.window?.isSecureContext
} = {}) {
  if (isSecureContext === false) {
    return false;
  }

  return Boolean(cryptoObj?.subtle);
}
