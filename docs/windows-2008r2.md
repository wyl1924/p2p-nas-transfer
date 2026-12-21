# 墨盒轻传 · Windows Server 2008 R2 SP1 x64

这是网页和信令服务兼容包。服务器不用安装 Go、Node.js 或桌面客户端。

1. 将 ZIP 完整解压到新目录，保留 `web` 文件夹。不要运行旧目录里的 `signal-server.exe`。
2. 双击新目录里的 `start.cmd`，保持窗口打开。默认监听 TCP 8080，按 Ctrl+C 停止。
3. 在服务器上打开 <http://127.0.0.1:8080/health> 检查服务。也可用 <http://127.0.0.1:8080/version> 确认版本为 `0.1.4`。
4. 在两台设备上用新版浏览器访问 `http://服务器内网IP:8080/`，把地址换成服务器的实际内网 IP。创建房间后，用 6 位房间号或邀请链接加入。服务器自带的旧版 IE 无需参与传输。

如果本机检查通过但其他设备打不开，请检查防火墙是否允许可信内网访问该端口。如果 8080 已被占用，在解压目录的命令提示符中运行以下命令，访问地址也改用 8081。

```bat
set "SIGNAL_ADDR=:8081"
start.cmd
```

**仅建议在受信任的内网中临时使用。** [Server 2008 R2](https://learn.microsoft.com/zh-cn/lifecycle/products/windows-server-2008-r2) 和本包使用的 [Go 1.20](https://go.dev/doc/devel/release) 已停止常规安全维护。请勿将旧服务器直接暴露到公网。公网部署请在受支持的系统上使用标准包及 HTTPS。

## English

This compatibility package hosts the web app and signaling service on Windows Server 2008 R2 SP1 x64. No Go, Node.js, or desktop client installation is needed.

1. Extract the entire ZIP into a new directory. Keep the `web` folder next to `signal-server.exe`.
2. Run `start.cmd` in the new directory and keep the window open. The default TCP port is 8080. Press Ctrl+C to stop.
3. On the server, check <http://127.0.0.1:8080/health> and verify that <http://127.0.0.1:8080/version> reports `0.1.4`.
4. On both devices, use a current browser to open the same URL, replacing the host in `http://192.168.1.100:8080/` with the server's LAN IP. Create a room and join using the six-digit code or invitation link. The server's old Internet Explorer is not needed.

If only the local health check works, check firewall access from the trusted LAN. If port 8080 is in use, run the commands above in Command Prompt and use port 8081 instead.

**For temporary use on trusted networks only.** Windows Server 2008 R2 and Go 1.20 no longer receive regular security updates. Keep this host off the public internet. For public access, use a supported system with the standard package and HTTPS.
