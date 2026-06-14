import assert from "node:assert/strict";
import test from "node:test";

import { deriveSignalHttpEndpoint, probeSignalServer } from "./signalProbe.js";

test("deriveSignalHttpEndpoint maps websocket URLs onto sibling HTTP endpoints", () => {
  assert.equal(
    deriveSignalHttpEndpoint("ws://127.0.0.1:8080/ws", "/health"),
    "http://127.0.0.1:8080/health"
  );
  assert.equal(
    deriveSignalHttpEndpoint("wss://example.com/api/ws", "/version"),
    "https://example.com/api/version"
  );
  assert.equal(
    deriveSignalHttpEndpoint("http://localhost:18080/ws", "/ice-config"),
    "http://localhost:18080/ice-config"
  );
});

test("probeSignalServer aggregates health, version and ice-config responses", async () => {
  const responses = new Map([
    [
      "http://127.0.0.1:8080/health",
      {
        ok: true,
        status: 200,
        body: {
          status: "ok"
        }
      }
    ],
    [
      "http://127.0.0.1:8080/version",
      {
        ok: true,
        status: 200,
        body: {
          version: "1.2.3"
        }
      }
    ],
    [
      "http://127.0.0.1:8080/ice-config",
      {
        ok: true,
        status: 200,
        body: {
          iceServers: [
            {
              urls: ["stun:stun.l.google.com:19302"]
            }
          ]
        }
      }
    ]
  ]);

  const result = await probeSignalServer("ws://127.0.0.1:8080/ws", {
    fetchImpl: async (url) => {
      const response = responses.get(url);
      assert.ok(response, `unexpected URL: ${url}`);

      return {
        ok: response.ok,
        status: response.status,
        async text() {
          return JSON.stringify(response.body);
        }
      };
    }
  });

  assert.equal(result.reachable, true);
  assert.equal(result.health.ok, true);
  assert.equal(result.health.statusText, "ok");
  assert.equal(result.version.version, "1.2.3");
  assert.deepEqual(result.iceConfig.stunUrls, ["stun:stun.l.google.com:19302"]);
});

test("probeSignalServer preserves partial failures when some endpoints are unavailable", async () => {
  const result = await probeSignalServer("ws://127.0.0.1:8080/ws", {
    fetchImpl: async (url) => {
      if (url.endsWith("/health")) {
        return {
          ok: true,
          status: 200,
          async text() {
            return JSON.stringify({
              status: "ok"
            });
          }
        };
      }

      throw new Error("network down");
    }
  });

  assert.equal(result.reachable, true);
  assert.equal(result.health.ok, true);
  assert.equal(result.version.ok, false);
  assert.equal(result.iceConfig.ok, false);
});
