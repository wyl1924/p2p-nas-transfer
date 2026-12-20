# 墨盒轻传 · 网页版 / Mohe Transfer for the web

## 中文

1. 解压整个 ZIP，保留程序旁的 `web/` 文件夹。在包含这两项的目录打开终端。
2. 在 macOS 或 Linux 运行 `./signal-server`，在 Windows PowerShell 运行 `.\signal-server.exe`。网页和信令共用一个进程，无需安装 Go 或 Node.js。
3. 本机试用时打开两个浏览器窗口，访问 <http://127.0.0.1:8080/>。在一个窗口创建房间，在另一个窗口输入 6 位房间号。连接加密就绪后选择文件，另一端会在校验通过后下载。
4. 手机或其他电脑需要访问同一个 **HTTPS** 网址。使用受信任的证书，将 `TLS_CERT_FILE` 和 `TLS_KEY_FILE` 设为证书和私钥文件路径后启动服务，或通过反向代理转发网页和 `/ws` 的 WebSocket 连接。把私钥放在 `web/` 之外。
5. 保持服务运行。按 Ctrl+C 停止。默认监听所有网络接口的 8080 端口。仅本机试用时，可在启动前将 `SIGNAL_ADDR` 设为 `127.0.0.1:8080`。

跨设备时，`127.0.0.1` 指向各自的设备。请在已部署的 HTTPS 页面上创建房间，再把链接或二维码发给对方。仅分享给可信的接收者。

[完整说明](https://github.com/wyl1924/p2p-nas-transfer#readme)

## English

1. Extract the entire ZIP. Open a terminal in the directory containing both the executable and the `web/` folder.
2. Run `./signal-server` on macOS or Linux, or `.\signal-server.exe` in Windows PowerShell. One process serves the web app and handles signaling. No Go or Node.js installation is required.
3. To test on one computer, open <http://127.0.0.1:8080/> in two browser windows. Create a room in one and enter the six-digit code in the other. Once the encrypted connection is ready, choose a file. The receiver downloads it after verification.
4. For another device, use the same **HTTPS** site on both devices. Set `TLS_CERT_FILE` and `TLS_KEY_FILE` to a trusted certificate and its private key before starting the server, or use a reverse proxy with WebSocket support for `/ws`. Keep the private key outside `web/`.
5. Keep the server running. Press Ctrl+C to stop. The default listener is port 8080 on all interfaces. For local testing only, set `SIGNAL_ADDR` to `127.0.0.1:8080` before starting the server.

Each device resolves `127.0.0.1` to itself. To pair with another device, create the room on your HTTPS site and share its link or QR code only with the intended recipient.

[Full guide](https://github.com/wyl1924/p2p-nas-transfer/blob/main/README.en.md)
