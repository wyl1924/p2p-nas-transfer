# 墨盒轻传 · 网页版 / Mohe Transfer for the web

## 中文

1. 解压整个 ZIP，在包含程序和 `web/` 的目录打开终端。
2. macOS 或 Linux 运行 `./signal-server`，Windows PowerShell 运行 `.\signal-server.exe`。无需安装 Go 或 Node.js。服务默认监听所有网络接口的 8080 端口，按 Ctrl+C 停止。
3. 在两台电脑、两部手机或一台电脑和一部手机上打开同一网址。请把示例中的 IP 或域名换成你的服务器地址。
   - 本机测试用两个浏览器窗口打开 <http://127.0.0.1:8080/>。
   - 局域网使用 `http://192.168.1.100:8080/`。
   - 公网使用 `http://transfer.example.com:8080/` 或 `http://203.0.113.10:8080/`。确保公网地址和端口可达，反向代理需支持 `/ws` 的 WebSocket 连接。
4. 一端点击「创建房间」，另一端用手机系统相机扫码、打开邀请链接或输入 6 位房间号。仅向接收人分享邀请。显示「文件已加密」或「已加密」后，点击「选择文件」。接收端校验通过后自动下载。

**局域网和公网都支持 HTTP + WS，无需证书。** 信令服务器只转发连接信息，不会收到你的文件名、大小或内容。文件分片采用端到端加密，接收端用 SHA-256 校验。网页和信令缺少 TLS 保护，可能被窃听或篡改。公网建议使用 HTTPS + WSS。

如需 HTTPS，在启动前将 `TLS_CERT_FILE` 和 `TLS_KEY_FILE` 设为受信任的证书和私钥路径，或在反向代理上配置 HTTPS。私钥放在 `web/` 之外。仅本机试用时，可将 `SIGNAL_ADDR` 设为 `127.0.0.1:8080`。

[完整说明](https://github.com/wyl1924/p2p-nas-transfer#readme)

## English

1. Extract the entire ZIP and open a terminal in the directory containing the executable and `web/`.
2. Run `./signal-server` on macOS or Linux, or `.\signal-server.exe` in Windows PowerShell. No Go or Node.js installation is required. The server listens on port 8080 on all interfaces by default. Press Ctrl+C to stop.
3. Open the same URL on two computers, two phones, or a computer and a phone. Replace the sample IP address or domain with your server’s address.
   - For a local test, open <http://127.0.0.1:8080/> in two windows on the server computer.
   - On a LAN, use `http://192.168.1.100:8080/`.
   - Over the internet, use `http://transfer.example.com:8080/` or `http://203.0.113.10:8080/`. The public host and port must be reachable. A reverse proxy must forward WebSocket connections at `/ws`.
4. Click 「创建房间」 to create a room. On the other device, scan the QR code with the phone’s camera app, open the invitation link, or enter the six-digit code. Share the invitation only with the intended recipient. When you see 「文件已加密」 or 「已加密」, click 「选择文件」 to choose a file. The receiver downloads it automatically after verification.

**HTTP and WS work on local networks and over the internet without a certificate.** The signaling server relays connection details. It never receives file names, sizes, or contents. File chunks are encrypted end to end. The receiver verifies each file with SHA-256. Without TLS, someone on the network could read or modify the page and signaling traffic. We recommend HTTPS and WSS for public networks.

To enable HTTPS, set `TLS_CERT_FILE` and `TLS_KEY_FILE` to the paths of a trusted certificate and its private key before starting the server, or configure HTTPS on a reverse proxy. Keep the key outside `web/`. For local testing only, set `SIGNAL_ADDR` to `127.0.0.1:8080`.

[Full guide](https://github.com/wyl1924/p2p-nas-transfer/blob/main/README.en.md)
