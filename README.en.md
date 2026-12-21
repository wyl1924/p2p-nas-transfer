<p align="center"><img src="desktop-client/public/logo-mohe-bear.png" width="88" height="88" alt="Mohe Bear"></p>

# Mohe Transfer

[简体中文](README.md) · English · [Web and desktop v0.1.3](https://github.com/wyl1924/p2p-nas-transfer/releases/tag/v0.1.3) · [Android v0.1.0](https://github.com/wyl1924/p2p-nas-transfer/releases/tag/v0.1.0)

## Overview

Mohe Transfer lets you send files and folders between two computers, two phones, or a computer and a phone. Open the same site on both devices and pair them with a six-digit room code, an invitation link, or a QR code. Files are encrypted end to end. No account or cloud storage is required.

You can also share a folder from the desktop app, then browse it and download individual files from another device. Keep both devices online throughout the transfer.

![Room pairing and file transfers in the Mohe Transfer web app, shown in Chinese](docs/web.png)

## Downloads

**Two computers can transfer files using just their browsers.** Open the same site on both devices, or host your own site by running the server package on a computer, NAS, or server. Two computers on the same local network can also connect directly using the desktop app.

| Platform | Desktop or mobile app | Self-hosted web app and signaling server |
| --- | --- | --- |
| Windows 10+ / Server 2016+ x64 | [Desktop ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-windows-x64.zip) | [Server ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-windows-amd64.zip) |
| Windows Server 2008 R2 SP1 x64 | Browser | [Compatibility ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.4/mohe-web-windows-2008r2-amd64.zip) |
| macOS Apple silicon | [Desktop ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-macos-arm64.zip) | [Server ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-macos-arm64.zip) |
| macOS Intel | [Desktop ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-macos-x64.zip) | [Server ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-macos-amd64.zip) |
| Linux x64 | [Desktop ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-linux-x64.zip) | [Server ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-linux-amd64.zip) |
| Linux ARM64 | Browser | [Server ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-linux-arm64.zip) |
| Android 8.0+ | [Test APK](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.0/mohe-android-debug.apk) | — |
| iPhone / iPad | Browser only. No IPA yet. | — |

**Server 2008 R2 SP1** — Extract the [compatibility package](docs/windows-2008r2.md) into a new folder and run `start.cmd`. The [standard server requires at least Windows 10 or Server 2016](https://go.dev/doc/go1.21#windows). The legacy system and Go 1.20 no longer receive regular security updates. Keep this version on a trusted LAN. [Compatibility package checksums](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.4/SHA256SUMS.txt).

Extract the entire desktop ZIP into its own folder. Open `墨盒轻传.app` or `MoheTransfer.exe`, or run `./MoheTransfer`. The macOS apps are signed locally and have not been notarized. The Windows app is unsigned. The Android APK uses a debug signature and is for testing only.

Verify downloads using the SHA-256 checksums for the [web and desktop apps v0.1.3](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/SHA256SUMS.txt) or the [Android app v0.1.0](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.0/SHA256SUMS.txt).

## Your first transfer

- **Local network** — On both computers, open 「局域网直连」 and click 「开启接收」 to enable receiving. Select the other computer from the list of nearby devices. This works without a signaling server.
- **Web** — Open the same site on both devices. On one device, click 「创建房间」 to create a room. On the other, scan the QR code with the phone’s camera app, open the invitation link, or enter the six-digit code. By default, you have 10 minutes to join. Share the invitation only with the intended recipient.
- **Desktop across networks** — Enter the same reachable signaling URL on both devices, such as `wss://transfer.example.com/ws`. Then create or join a room. The default URL, `ws://127.0.0.1:8080/ws`, points to the local computer.
- **Send and receive files** — When using HTTP across devices, wait for 「文件已加密」 before selecting or dragging in files or folders. HTTPS, localhost, and the desktop app show 「已加密」. The web app downloads received files automatically by default. Clear the checkbox to download them manually after verification. The desktop app can export multiple files at once while preserving relative paths.
- **Browse a shared folder** — In the desktop app, click 「选择共享目录」 to choose a folder. In the web app, open 「浏览对端共享目录」, click 「浏览远端共享」 to browse, then 「拉取文件」 to download a file. To stop sharing, click 「清空共享目录」 on the desktop. Download videos before playing them.

The web and desktop apps transfer files over WebRTC data channels. They use ECDH P-256 and HKDF to derive keys, AES-256-GCM to encrypt each chunk, and SHA-256 to verify files. The signaling server pairs devices and relays connection details. File names, sizes, and contents travel over the data channel between devices and are never sent to the signaling server. If direct connections are blocked, you can configure TURN to relay encrypted traffic. Open 「设置与诊断」 to view the connection path and logs.

## Run the web server

Extract the server ZIP and open a terminal in the directory containing `web/`. Run `./signal-server`, or `.\signal-server.exe` in Windows PowerShell. No development tools are required. To test locally, open <http://127.0.0.1:8080/> in two browser windows.

**HTTP works on local networks and over the internet.** The server defaults to port 8080 and needs no certificate for HTTP. Open the same URL on both devices, replacing the example address with your server’s address.

- On a LAN, use a URL like `http://192.168.1.100:8080/`.
- Over the internet, use a URL like `http://transfer.example.com:8080/` or `http://203.0.113.10:8080/`. The public host and port must be reachable. If you use a reverse proxy, forward WebSocket connections at `/ws` as well.

WebRTC, file chunk encryption, and SHA-256 verification still work over HTTP. Without [TLS protection](https://developer.mozilla.org/en-US/docs/Web/Security/Defenses/Transport_Layer_Security), someone on the network could read or modify the page and WS signaling traffic. **Use HTTPS and WSS on public networks whenever possible.** See the [bundled quick start guide](docs/web-quickstart.md).

| Environment variable | Purpose and default |
| --- | --- |
| `SIGNAL_ADDR` | Listen address, default `:8080`. The Node.js server also accepts `PORT`. |
| `WEB_DIST_DIR` | Directory for static files. The packaged server defaults to `./web`. |
| `ROOM_TTL_MINUTES` | Time allowed to join a room, in minutes. Defaults to `10`. |
| `ICE_STUN_URLS` | Comma-separated STUN URLs. Defaults to `stun:stun.l.google.com:19302`. |
| `ICE_TURN_URLS` | Optional comma-separated TURN URLs. |
| `ICE_TURN_USERNAME`, `ICE_TURN_CREDENTIAL` | TURN username and credential. Clients receive these values, so use short-lived credentials with usage limits. |
| `TLS_CERT_FILE`, `TLS_KEY_FILE` | Set both certificate and private key paths to enable HTTPS. Keep the private key outside the static files directory. |

The server exposes `/`, `/ws`, `/health`, `/version`, and `/ice-config`. The web app connects to `/ws` on the same origin using WS for HTTP and WSS for HTTPS. Add `?room=123456` to the URL to join a room automatically.

## Run from source

Use Node.js 22.12+ and pnpm 10. Run these commands from the repository root to serve the web app and signaling through the built-in Node.js server.

```sh
pnpm install --frozen-lockfile
pnpm test
pnpm build:web
pnpm start:web
```

- **Desktop** — After building the web app, run `pnpm --filter desktop-client start` in a second terminal. For development, run `pnpm dev:web` and set `ELECTRON_RENDERER_URL=http://127.0.0.1:5173` before starting Electron. Use `VITE_DEFAULT_SIGNAL_URL` to set the default signaling URL.
- **Go server** — Use [Go 1.26+](signal-server/go.mod). After building the web app, run `go test ./...` and `go run ./cmd/server` in `signal-server/`. Choose either Go or Node.js, as both use the same port by default.
- **Desktop and server packages** — Run `pnpm build:web` first. To package the Go server and web app, install Go and zip, then run `VERSION=0.1.3 sh scripts/package-server.sh`. To build desktop packages, run `bash scripts/package-desktop.sh` on macOS with the Xcode Command Line Tools installed. Packages appear in `dist/release/`.
- **Server 2008 R2** — After building the web UI, select Go 1.20.14 on `PATH` and run `VERSION=0.1.4 sh scripts/package-server.sh --windows-2008r2`. This uses a separate module file and leaves the standard Go build unchanged.
- **Android** — Install JDK 17, Android SDK 35, and Build Tools 35.0.0. Run `./gradlew testDebugUnitTest assembleDebug` in `android-client/`. The APK appears in `app/build/outputs/apk/debug/`.
- **iOS** — Run `swift build` in `ios-client/` to check the core library. Use XcodeGen to run `xcodegen generate`, then open `P2PTransferiOS.xcodeproj` in a full Xcode installation and configure signing.

[Shared protocol](packages/shared-protocol/src/index.js) · [Development progress](docs/development-progress.md) · [Product plan](docs/p2p-cross-platform-prd.md)
