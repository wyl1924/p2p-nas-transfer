<p align="center"><img src="desktop-client/public/logo-mohe-bear.png" width="88" height="88" alt="墨盒熊"></p>

# 墨盒轻传

简体中文 · [English](README.en.md) · [网页与桌面端 v0.1.3](https://github.com/wyl1924/p2p-nas-transfer/releases/tag/v0.1.3) · [Android v0.1.0](https://github.com/wyl1924/p2p-nas-transfer/releases/tag/v0.1.0)

## 简介

墨盒轻传支持两台电脑之间、两部手机之间，以及电脑与手机之间互传文件和文件夹。两台设备打开同一网页，用 6 位房间号、邀请链接或扫码配对即可。文件端到端加密，无需注册或上传到网盘。

想从电脑上取文件时，在桌面端共享一个目录，另一端就可以浏览并按需下载。传输期间，双方需要保持在线。

![墨盒轻传网页版的房间配对与文件传输界面](docs/web.png)

## 下载

**两台电脑都可以直接用浏览器互传。** 有可用站点时，双方打开同一网址即可。要自己搭建站点，请在电脑、NAS 或服务器上运行网页服务包。同一局域网内的两台电脑也可以安装桌面端直连。

| 系统 | 桌面端或移动端 | 自托管网页与信令服务 |
| --- | --- | --- |
| Windows 10+ / Server 2016+ x64 | [桌面端 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-windows-x64.zip) | [服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-windows-amd64.zip) |
| Windows Server 2008 R2 SP1 x64 | 浏览器 | [兼容服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.4/mohe-web-windows-2008r2-amd64.zip) |
| macOS Apple 芯片 | [桌面端 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-macos-arm64.zip) | [服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-macos-arm64.zip) |
| macOS Intel | [桌面端 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-macos-x64.zip) | [服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-macos-amd64.zip) |
| Linux x64 | [桌面端 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-desktop-linux-x64.zip) | [服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-linux-amd64.zip) |
| Linux ARM64 | 浏览器 | [服务包 ZIP](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/mohe-web-linux-arm64.zip) |
| Android 8.0+ | [测试版 APK](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.0/mohe-android-debug.apk) | — |
| iPhone / iPad | 浏览器，暂无 IPA | — |

**Server 2008 R2 SP1** 请将[兼容包](docs/windows-2008r2.md)解压到新目录，双击 `start.cmd`。[标准服务包要求 Windows 10 或 Server 2016 及以上版本](https://go.dev/doc/go1.21#windows)。旧系统和 Go 1.20 已停止常规安全维护，兼容包仅建议在可信内网临时使用。[兼容包校验值](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.4/SHA256SUMS.txt)。

将桌面端 ZIP 完整解压到独立目录，打开 `墨盒轻传.app`、`MoheTransfer.exe` 或运行 `./MoheTransfer`。macOS 包仅做了本地签名，未经公证，Windows 包未签名。Android 使用调试签名，仅供测试。

下载后可用[网页与桌面端 v0.1.3](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.3/SHA256SUMS.txt) 或[Android v0.1.0](https://github.com/wyl1924/p2p-nas-transfer/releases/download/v0.1.0/SHA256SUMS.txt) 的 SHA-256 清单核对文件。

## 第一次传文件

- **局域网**　两台电脑都在「局域网直连」中点击「开启接收」，再从附近设备中选择对方。此方式无需搭建信令服务。
- **网页**　双方打开同一站点。一端点击「创建房间」，另一端用手机系统相机扫码、打开邀请链接或输入 6 位房间号。房间默认等待 10 分钟。只把邀请发给接收人。
- **桌面端跨网**　双方填写同一个可访问的信令地址，如 `wss://transfer.example.com/ws`，再创建或加入房间。默认的 `ws://127.0.0.1:8080/ws` 指向本机。
- **收发文件**　通过 HTTP 跨设备访问时，等页面显示「文件已加密」再选择或拖入文件、文件夹。HTTPS、本机 localhost 和桌面端显示「已加密」。网页默认自动下载，可取消勾选并在校验后手动下载。桌面端可批量导出并保留相对路径。
- **轻量 NAS**　桌面端点击「选择共享目录」。网页端依次点击「浏览对端共享目录」「浏览远端共享」「拉取文件」。用完后在桌面端点击「清空共享目录」停止共享。视频需下载后播放。

网页和桌面端通过 WebRTC 数据通道传输文件，使用 ECDH P-256、HKDF 和 AES-256-GCM 加密分片，并用 SHA-256 校验文件。信令服务器负责配对和转发连接信息。文件名、大小和内容通过设备间的数据通道传输，不会发给信令服务器。若直连受限，可配置 TURN 转发加密流量。通过「设置与诊断」查看连接路径和日志。

## 运行网页服务

解压服务包，进入包含 `web/` 的目录，运行 `./signal-server`，Windows PowerShell 下运行 `.\signal-server.exe`。无需安装开发工具。可在本机用两个浏览器窗口打开 <http://127.0.0.1:8080/> 测试。

**局域网和公网都支持 HTTP。** 默认使用 8080 端口，无需证书。两端打开相同的网址，把示例地址换成你的服务器地址。

- 局域网可用 `http://192.168.1.100:8080/`。
- 公网可用 `http://transfer.example.com:8080/` 或 `http://203.0.113.10:8080/`。确保域名或公网 IP 和端口可达，使用反向代理时需转发 `/ws` 的 WebSocket 连接。

HTTP 下仍使用 WebRTC、文件分片加密和 SHA-256 校验。网页和 WS 信令缺少 [TLS 保护](https://developer.mozilla.org/zh-CN/docs/Web/Security/Defenses/Transport_Layer_Security)，可能被窃听或篡改。**公网建议使用 HTTPS 和 WSS。** 详见[随包启动说明](docs/web-quickstart.md)。

| 环境变量 | 用途与默认值 |
| --- | --- |
| `SIGNAL_ADDR` | 监听地址，默认 `:8080`。Node.js 版也支持 `PORT` |
| `WEB_DIST_DIR` | 指定静态网站目录。服务包默认读取 `./web` |
| `ROOM_TTL_MINUTES` | 等待加入的分钟数，默认 `10` |
| `ICE_STUN_URLS` | STUN 地址，默认 `stun:stun.l.google.com:19302`，多个地址用逗号分隔 |
| `ICE_TURN_URLS` | 可选 TURN 地址，多个地址用逗号分隔 |
| `ICE_TURN_USERNAME`、`ICE_TURN_CREDENTIAL` | TURN 用户名和凭据，会下发给客户端，建议使用短期、限额凭据 |
| `TLS_CERT_FILE`、`TLS_KEY_FILE` | 同时指定证书和私钥路径可启用 HTTPS，私钥放在静态目录外 |

服务提供 `/`、`/ws`、`/health`、`/version` 和 `/ice-config`。网页默认连接同源 `/ws`，HTTP 使用 WS，HTTPS 使用 WSS。链接带 `?room=123456` 时自动加入房间。

## 从源码运行

使用 Node.js 22.12+ 和 pnpm 10。在仓库根目录执行以下命令，即可用内置 Node.js 服务托管网页和信令。

```sh
pnpm install --frozen-lockfile
pnpm test
pnpm build:web
pnpm start:web
```

- **桌面端**　构建网页后，在另一终端执行 `pnpm --filter desktop-client start`。开发时可用 `pnpm dev:web`，并在启动 Electron 前设置 `ELECTRON_RENDERER_URL=http://127.0.0.1:5173`。用 `VITE_DEFAULT_SIGNAL_URL` 指定默认信令地址。
- **Go 服务**　使用 [Go 1.26+](signal-server/go.mod)。构建网页后，在 `signal-server/` 执行 `go test ./...` 和 `go run ./cmd/server`。与 Node.js 服务任选其一，默认端口相同。
- **桌面与服务打包**　先执行 `pnpm build:web`。使用 `VERSION=0.1.3 sh scripts/package-server.sh` 打包 Go 服务和网页，需安装 Go 和 zip。在装有 Xcode 命令行工具的 macOS 上执行 `bash scripts/package-desktop.sh` 生成桌面包。产物位于 `dist/release/`。
- **Server 2008 R2 兼容包**　构建网页后，在 `PATH` 中选择 Go 1.20.14，运行 `VERSION=0.1.4 sh scripts/package-server.sh --windows-2008r2`。兼容包使用独立的模块文件，标准包仍使用 Go 1.26 及以上版本。
- **Android**　准备 JDK 17、Android SDK 35 和 Build Tools 35.0.0，在 `android-client/` 执行 `./gradlew testDebugUnitTest assembleDebug`。APK 在 `app/build/outputs/apk/debug/`。
- **iOS**　在 `ios-client/` 执行 `swift build` 检查核心库。使用 XcodeGen 运行 `xcodegen generate`，在完整 Xcode 中打开 `P2PTransferiOS.xcodeproj` 并配置签名。

[共享协议](packages/shared-protocol/src/index.js) · [开发进度](docs/development-progress.md) · [产品方案](docs/p2p-cross-platform-prd.md)
