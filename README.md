# P2P 互传

跨平台客户端 P2P 文件传输项目，目标覆盖 `Windows / macOS / Linux / Android / iOS`。  
MVP 固定只做两条路径：

- 路径 1：同 WiFi 局域网直连
  - 本地发现
  - 本地信令
  - 设备间直接传文件
- 路径 2：公网 P2P 直连
  - Go WebSocket 信令
  - STUN 打洞
  - 设备间直接传文件

当前代码层主功能已基本补齐，剩余主要是 `Electron 宿主联调`、`Android/iOS 真机编译验证` 和 `发布打包收口`。

## 功能

### 已完成的核心能力

- 同 WiFi 局域网模式：附近设备发现、本地信令、完全不走服务端信令
- 公网 P2P 模式：房间创建、加入、WebSocket 信令、STUN 打洞
- 桌面端配对：6 位房间号、邀请串、二维码展示、摄像头扫码、图片扫码
- 移动端配对：二维码扫码、邀请串回填、`p2p://join?...` 深链打开
- 文件传输：单文件、多文件、文件夹批量发送，目录相对路径保留
- 可靠性：分片、SHA-256 校验、失败重试、会话内续传、跨重启恢复首版
- 安全性：`ECDH P-256 + HKDF + AES-256-GCM` 应用层端到端加密
- 可观测性：连接类型、速度、剩余时间、诊断面板、信令自检、排障建议
- 移动端外部入口：Android 系统分享导入待发送区，iOS 分享扩展导入区

### 当前边界

- `TURN` 不在 MVP 内，跨网遇到对称 NAT、部分校园网或部分蜂窝网时可能直连失败
- Android 代码已收口到宿主构建入口，但当前环境下 `Android SDK Platform 35` 安装未完成
- iOS Core 可 `swift build`，但 App 宿主和真机联调还没最终验证
- 桌面端渲染层已可构建，Electron 宿主级完整打包和跨平台安装包联调还未最终收口

## 项目结构

- `desktop-client`：Electron + Vue 3 桌面客户端
- `android-client`：Kotlin Android 客户端
- `ios-client`：Swift / SwiftUI iOS 客户端
- `signal-server`：Go 信令服务
- `packages/shared-protocol`：共享协议与工具
- `docs`：方案文档和开发进度

## 部署

### 1. 基础环境

- Node.js `20+`
- `pnpm`
- Go `1.26+`（以 [signal-server/go.mod](/Users/wyl/Documents/GitHub/p2p/signal-server/go.mod) 为准）
- Android 构建：JDK `17`、Android SDK、Build Tools `35.0.0`
- iOS 构建：Xcode、`xcodegen`、iOS SDK

### 2. 安装依赖

```bash
pnpm install
```

### 3. 部署信令服务

开发环境直接启动：

```bash
cd signal-server
go run ./cmd/server
```

生产环境建议先编译再部署：

```bash
cd signal-server
go build -o bin/signal-server ./cmd/server
./bin/signal-server
```

### 4. 服务端环境变量

- `SIGNAL_ADDR`：监听地址，默认 `:8080`
- `ICE_STUN_URLS`：STUN 地址列表，默认 `stun:stun.l.google.com:19302`
- `ROOM_TTL_MINUTES`：房间有效期，默认 `10`

### 5. 信令服务接口

- `GET /health`
- `GET /version`
- `GET /ice-config`
- `GET /ws`

## 启动

### 桌面端开发启动

终端 1：

```bash
pnpm --filter desktop-client dev
```

终端 2：

```bash
ELECTRON_RENDERER_URL=http://127.0.0.1:5173 pnpm --filter desktop-client start
```

可选环境变量：

- `VITE_DEFAULT_SIGNAL_URL`：桌面端默认显示的信令地址

### 协议与前端测试

```bash
pnpm test
```

仅跑协议测试：

```bash
pnpm test:protocol
```

### Android 本地启动 / 校验

```bash
cd android-client
./gradlew --version
./gradlew help
```

如本机 Android SDK 完整，可继续：

```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```

### iOS 本地启动 / 校验

先生成 Xcode 工程：

```bash
cd ios-client
xcodegen generate
```

Core 层编译检查：

```bash
swift build
```

如需在 Xcode 打开：

```bash
open P2PTransferiOS.xcodeproj
```

## 打包

### 桌面端

当前仓库已支持渲染层正式构建：

```bash
pnpm --filter desktop-client build
```

说明：

- 这一步会生成 `desktop-client/dist`
- 当前仓库还没有最终收口 `exe / dmg / deb` 安装包流水线，Electron 宿主打包仍需在完成宿主联调后补最终发布脚本

### Go 信令服务

```bash
cd signal-server
go build -o bin/signal-server ./cmd/server
```

### Android

```bash
cd android-client
./gradlew assembleDebug
./gradlew assembleRelease
```

说明：

- 当前代码已补齐 `gradlew` / `gradle-wrapper`
- 若本机 Android 35 平台包未安装完成，构建会卡在 SDK 安装阶段

### iOS

```bash
cd ios-client
xcodegen generate
xcodebuild -project P2PTransferiOS.xcodeproj -scheme P2PTransferiOS -configuration Release -sdk iphoneos archive -archivePath build/P2PTransferiOS.xcarchive
```

说明：

- 代码层已具备 App、Share Extension、深链和局域网主链路
- 最终归档、签名、TestFlight / App Store 发布仍需真机与签名环境验证

## 当前验证状态

- `pnpm test`：通过
- `pnpm --filter desktop-client build`：通过
- `cd ios-client && swift build`：通过
- `cd android-client && ./gradlew --version`：通过
- `cd android-client && ./gradlew help`：通过

更细的开发状态见：

- [docs/development-progress.md](/Users/wyl/Documents/GitHub/p2p/docs/development-progress.md)
- [docs/p2p-cross-platform-prd.md](/Users/wyl/Documents/GitHub/p2p/docs/p2p-cross-platform-prd.md)
