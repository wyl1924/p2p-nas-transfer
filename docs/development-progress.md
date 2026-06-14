# 轻传 NAS 项目开发进度

更新时间：2026-06-14

关联文档：

- 产品/技术方案：[p2p-cross-platform-prd.md](/Users/wyl/Documents/GitHub/p2p-nas-transfer/docs/p2p-cross-platform-prd.md)

## 1. MVP 范围锁定

MVP 只做两条路径：

- 路径 1：同 WiFi 局域网直连
  - 本地发现
  - 本地信令
  - 设备间直传
- 路径 2：公网 P2P 直连
  - Go WebSocket 信令
  - STUN 打洞
  - 设备间直传

明确不在 MVP 内：

- TURN 中继
- 浏览器/H5 版本
- Android 正式交付
- iOS 正式交付
- 断点续传完整闭环
- 云端记录/账号体系

## 2. 当前阶段判断

当前阶段：`桌面端应用层加密、邀请串配对、房间有效期/一次性会话、桌面端二维码展示/摄像头扫码/图片扫码自动加入、局域网短时配对口令自动刷新、发送队列跨重启恢复、本地传输历史跨重启保留、已接收文件缓存懒恢复、连接诊断面板、信令服务自检、连接分析与排障建议、拖拽发送、文件夹批量发送与接收端批量导出已接入；Electron 二进制已通过项目内镜像补齐，但本轮按计划不做宿主联调；Android 端已继续推进到信令 WebSocket / room create-join / WebRTC DataChannel / ECDH+HKDF+AES-GCM 握手 / 文件选择发送 / 最近接收文件导出 / 单文件收发状态面板主链路，并补上 UDP 局域网发现、本地 HTTP 信令入口、短时配对口令轮换、开启接收/附近设备/点选直连 UI、多文件选择 + 串行发送队列、发送队列跨重启恢复 / 本地传输历史恢复 / 最近接收文件缓存恢复 / 断线回队列重连继续发送、接收中间态跨重启续传、系统分享导入待发送区、`p2p://` 邀请串深链拉起，以及 `Gradle Wrapper + AGP 8.6.1 + buildTools 35.0.0` 构建入口收口；iOS 端已从 Swift Core 包、信令/协议/加密/RoomController、SwiftUI 页面壳继续推进到 UDP 局域网发现、本地 TCP/HTTP 信令入口、RoomController 局域网收发控制、SwiftUI“同 WiFi 直连”入口、多文件导入 + 串行发送队列、发送队列跨重启恢复 / 本地传输历史恢复 / 最近接收文件缓存恢复 / 断线回队列重连继续发送、接收中间态跨重启续传，以及相机扫码 / 二维码图片识别 / 系统分享扩展与共享导入区首版，并补上 `p2p://` 深链打开；轻量 NAS 模式首版已继续推进到“共享协议新增目录浏览 / 主动拉取消息、桌面端共享目录宿主 IPC、桌面端远端浏览 UI、Android/iOS 远端浏览与主动拉取入口”，当前主目标转为这一组代码链路的宿主联调与发布收口`

当前已完成的是“联机底座”、“客户端框架”、“桌面端文件传输增强首版”、“连接失败提示首版”、“会话级断点续传首版”、“大包稳定性增强首版”、“局域网发现体验增强首版”、“跨重启续传持久化首版”、“多文件批量续传策略首版”、“桌面端中文文案统一首版”、“桌面端前端拆包优化首版”、“桌面端文件夹批量发送首版”、“接收端批量导出首版”、“桌面端拖拽发送首版”、“桌面端应用层端到端加密首版”、“公网邀请串配对首版”、“桌面端二维码展示 / 摄像头扫码 / 图片扫码自动加入首版”、“服务端房间有效期 / 一次性会话首版”、“局域网短时配对口令自动刷新首版”、“发送队列跨重启恢复首版”、“本地传输历史持久化首版”、“已接收文件缓存懒恢复首版”、“连接诊断面板首版”、“信令服务自检首版”、“连接分析与排障建议首版”、“Electron 镜像源与二进制补齐首版”，以及“Android 协议 / 邀请串 / 信令端点 / 传输工具 / 连接分析 / ECDH+HKDF+AES-GCM 安全通道 + 二维码展示 / 扫码导入 / 配对参数解析 UI 骨架 + 信令自检服务 + 配对草稿状态层 + 信令 WebSocket client + room create/join 状态机 + WebRTC DataChannel 会话包装 + 文件选择发送 + 最近接收文件导出 + 单文件 manifest/resume/chunk/complete 首版 + UDP 局域网发现 / 本地 HTTP 信令入口 / 配对口令轮换 / 附近设备列表与点选直连首版 + 多文件选择 / 串行发送队列首版 + 发送队列跨重启恢复 / 本地历史恢复 / 最近接收文件缓存恢复 / 断线回队列重连继续发送首版 + 接收中间态跨重启续传首版 + 系统分享导入待发送区 / `ACTION_SEND` / `ACTION_SEND_MULTIPLE` / `p2p://` 深链拉起首版 + `Gradle Wrapper` / `AGP 8.6.1` / `buildTools 35.0.0` 构建入口收口”，同时已补上“iOS Swift Package Core、协议编解码、信令端点推导、信令自检、Pairing Draft、CryptoKit 版 ECDH+HKDF+AES-GCM 安全通道、WebRTC 会话桥接层、RoomController、SwiftUI 内容页与 XcodeGen 工程描述首版”，并继续推进到“iOS UDP 局域网发现 / 本地 TCP/HTTP 信令入口 / RoomController 局域网收发控制 / SwiftUI 同 WiFi 直连入口首版 + 多文件导入 / 串行发送队列首版 + 发送队列跨重启恢复 / 本地历史恢复 / 最近接收文件缓存恢复 / 断线回队列重连继续发送首版 + 接收中间态跨重启续传首版 + 相机扫码 / 二维码图片识别 / 分享扩展与共享导入区首版 + `p2p://` 深链打开首版”。在此基础上，本轮新增开发方向为“轻量 NAS 模式首版”：远端目录浏览、共享目录列表获取、按文件主动拉取，并继续复用既有 `manifest -> resume -> encrypted chunk -> complete` 加密传输链路。当前还缺少这部分新能力的代码闭环，以及跨端宿主联调、Android/iOS 宿主编译验证与发布收口能力，因此目前仍不能算 MVP 可交付版本。

## 3. 模块进度

| 模块 | 状态 | 说明 |
| --- | --- | --- |
| 项目目录与工作区 | 已完成 | 已建立 `desktop-client`、`android-client`、`signal-server`、`packages/shared-protocol`、`docs` |
| 共享协议定义 | 已完成 | 已落消息类型、房间码规则、局域网发现消息、基础工具函数 |
| 协议单测 | 已完成 | `pnpm test:protocol` 通过 |
| Go 信令服务 | 已完成 | 已实现 `/ws`、`/health`、`/ice-config`、房间创建/加入、offer/answer 转发 |
| Go 服务本地编译 | 已完成 | 已使用本地临时 Go 工具链完成 `go build ./...` |
| Go 服务健康检查 | 已完成 | 本地启动后 `GET /health` 返回 `{"status":"ok"}` |
| 局域网发现服务 | 已完成 | Electron 主进程已实现 UDP multicast 发现与设备列表维护 |
| 局域网本地信令入口 | 已完成 | 已实现本地 HTTP 握手入口 `/pair/offer` |
| 桌面端 UI 骨架 | 已完成 | 已有房间配对、局域网接收、附近设备、状态日志界面 |
| WebRTC 会话骨架 | 已完成 | 已有 offer/answer 建连流程与 DataChannel 基础封装 |
| 桌面端前端构建 | 已完成 | `pnpm --filter desktop-client build` 通过 |
| 文件传输层 | 已完成（增强首版） | 已实现多文件顺序队列、失败重试、分片发送、接收重组、SHA-256 校验、下载链接生成、速度与 ETA 展示 |
| 文件传输与拖拽工具测试 | 已完成 | 已补 `formatBytes`、发送元数据、接收元数据、SHA-256 与拖拽目录解析相关测试 |
| 原生保存文件能力 | 已完成（桌面宿主接入） | Electron 主进程已提供保存对话框与本地落盘 IPC，渲染层已接入“Save To Device” |
| 连接失败与诊断提示 | 已完成（首版） | 已增加连接状态提示卡、LAN 握手超时提示、P2P DataChannel 打开超时提示、ICE/连接失败提示 |
| 会话级断点续传 | 已完成（首版） | 已实现同一应用会话内的分片保留、续传协商、重连后按已收进度继续发送 |
| 大包传输稳定性增强 | 已完成（首版） | 已增加发送窗口节流、周期性让出主线程、chunk 级状态提示、续传进度提示 |
| 局域网发现体验增强 | 已完成（首版） | 已增加 LAN 状态摘要卡、最近刷新时间、无设备时的定向排查提示 |
| 跨重启续传持久化 | 已完成（首版） | 已接入 IndexedDB 分片持久化、启动清理过期缓存、同文件恢复已收进度后继续协商 |
| 多文件批量续传策略 | 已完成（首版） | 已将队列升级为带状态批量任务，支持 queued/sending/completed/failed/skipped 跟踪、失败重试、完成清理 |
| 桌面端中文文案统一 | 已完成（首版） | 已统一主界面操作文案、连接状态标签、队列状态与续传/校验提示为中文展示 |
| 桌面端前端拆包优化 | 已完成（首版） | 已完成 Element Plus 按需注册与 Vite manualChunks 拆包，消除单个 JS chunk 超 500 kB 的构建告警 |
| 桌面端文件夹批量发送 | 已完成（首版） | 已支持选择文件夹入队、传输 `relativePath`、区分目录内同名文件，并为保存对话框预填相对目录结构 |
| 接收端批量导出 | 已完成（首版） | 已支持一次选择导出目录，顺序写出所有已接收文件，并按相对路径恢复目录结构、自动避免重名覆盖 |
| 桌面端拖拽发送 | 已完成（首版） | 已支持拖拽单文件、多文件和文件夹入队，递归展开目录并保留 `relativePath`，同时拦截窗口默认文件拖放行为，避免误打开本地文件 |
| 应用层端到端加密 | 已完成（首版） | 已实现 `ECDH P-256 + HKDF + AES-256-GCM` 会话密钥协商，文件分片发送前加密、接收后解密，并新增握手状态展示 |
| 公网邀请串配对 | 已完成（首版） | 已支持生成 `p2p://join?...` 邀请串、复制房间号/邀请串，并允许另一台客户端直接粘贴邀请串加入 |
| 桌面端二维码配对 | 已完成（首版） | 已支持根据邀请串生成二维码展示、摄像头扫码、二维码图片识别，并在识别后自动导入邀请串并发起加入房间 |
| 房间有效期与一次性会话 | 已完成（首版） | 服务端已加入默认房间有效期、过期拒绝加入、第二设备离开后关闭房间，并主动回收长时间无人加入的空闲房间；桌面端已展示房间有效期与失效后的本地状态收口 |
| 局域网短时配对口令自动刷新 | 已完成（首版） | 已为 LAN 本地信令加入短时 token + 4 位配对码、过期拒绝、单请求占用、收到连接请求后自动轮换，并同步到发现广播与桌面端状态展示 |
| 发送队列跨重启恢复 | 已完成（首版） | 已为桌面端保存未完成发送队列元数据，支持在应用重启后恢复本地仍可访问的源文件路径，并在重新建连后继续发送 |
| 本地传输历史持久化 | 已完成（增强首版） | 已支持跨重启保留最近传输记录、清空历史，并把手动保存/批量导出的本机路径写回历史记录 |
| 已接收文件缓存懒恢复 | 已完成（首版） | 已为最近已接收文件增加本地缓存与懒恢复能力，重启后仍可再次导出；为避免无限占用空间，当前仅缓存单文件不超过 `256 MB` 的记录，并在启动时清理孤立缓存 |
| 连接诊断面板 | 已完成（首版） | 已支持基于 WebRTC stats 刷新并展示已选 candidate pair、host/srflx/relay 候选类型、地址、协议、RTT、已发/已收字节和缓冲区信息，并可复制诊断摘要 |
| 信令服务自检 | 已完成（首版） | 已支持从客户端直接检查 `/health`、`/version` 和 `/ice-config`，展示健康状态、服务版本与 STUN 配置，并复制检查结果，便于部署和联调排障 |
| 连接分析与排障建议 | 已完成（首版） | 已结合信令自检、ICE 状态、已选路径、已收集候选类型与 MVP 无 TURN 边界，直接输出用户可执行的排障建议，并在未选中 candidate pair 时保留候选观测信息 |
| Go 服务版本接口 | 已完成 | 已增加 `/version` 接口，返回当前信令服务版本标识 |
| Electron 二进制与宿主启动条件 | 已完成 | 已通过项目内 `.npmrc` 镜像配置、`pnpm` build script 白名单与定向安装脚本补齐本地 Electron 二进制；本轮按要求暂不继续宿主联调 |
| 轻量 NAS 模式 | 已完成（首版代码接入，待宿主联调） | 已在现有 DataChannel 与加密传输层之上补上共享目录浏览、目录列表响应、按文件主动拉取控制消息；桌面端已补共享目录选择 / IPC / 远端浏览 UI，Android 与 iOS 已补远端目录浏览与主动拉取客户端入口。第一阶段仍以“桌面端共享目录作为主共享源”为准，不替代现有推送发送模式，也不实现真流式视频播放 |
| Android 客户端 | 已开始（主链路 + LAN + 分享/深链 + 构建入口收口） | 已建立 Android 工程骨架、主 Activity、协议常量、邀请串/局域网配对工具、信令端点推导、控制消息模型、传输工具、连接分析器、Kotlin 版 `ECDH P-256 + HKDF + AES-GCM` 安全通道、二维码展示/扫码导入/配对参数解析 UI、信令自检服务、配对草稿状态层、WebSocket 信令 client、room create/join 状态机、Google WebRTC SDK 会话封装、文件选择发送、最近接收文件导出、单文件收发状态面板，以及 UDP 局域网发现、本地 HTTP 信令入口、短时配对口令轮换、附近设备点选直连 UI、多文件串行发送队列、发送队列跨重启恢复、本地传输历史恢复、最近接收文件缓存恢复、断线回队列重连继续发送、接收中间态跨重启续传、系统分享导入待发送区、`p2p://` 深链拉起、`gradlew` / `gradle-wrapper`、`AGP 8.6.1` 与 `buildTools 35.0.0`；当前已完成 `./gradlew --version` 与 `./gradlew help`，尚待 Android 35 平台包安装完成后的本地编译与真机联调 |
| iOS 客户端 | 已开始（Core / App 壳 + LAN + 扫码分享/深链首版） | 已建立 `ios-client` 目录、Swift Package Core、协议编解码、信令自检、Pairing Draft、CryptoKit 版 `ECDH P-256 + HKDF + AES-GCM`、WebRTC 桥接层、RoomController、SwiftUI 页面壳与 XcodeGen `project.yml`，并继续补上 UDP 局域网发现、本地 TCP/HTTP 信令入口、RoomController 局域网收发控制、SwiftUI 同 WiFi 直连入口、多文件串行发送队列、发送队列跨重启恢复、本地传输历史恢复、最近接收文件缓存恢复、断线回队列重连继续发送、接收中间态跨重启续传、相机扫码 / 二维码图片识别、共享导入区与分享扩展 target，以及 `p2p://` 深链打开；尚待宿主编译与真机联调 |

## 4. 本次已落代码

### 服务端

- [signal-server/cmd/server/main.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/cmd/server/main.go)
- [signal-server/internal/server/handler.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/internal/server/handler.go)
- [signal-server/internal/server/hub.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/internal/server/hub.go)
- [signal-server/internal/ws/conn.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/internal/ws/conn.go)

### 客户端

- [desktop-client/src/renderer/App.vue](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/App.vue)
- [desktop-client/src/renderer/styles.css](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/styles.css)
- [desktop-client/src/renderer/services/signalingClient.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/signalingClient.js)
- [desktop-client/src/renderer/services/webrtcSession.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/webrtcSession.js)
- [desktop-client/src/renderer/services/fileTransfer.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/fileTransfer.js)
- [desktop-client/src/renderer/services/receivedFileStore.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/receivedFileStore.js)
- [desktop-client/src/renderer/services/outgoingQueueStore.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/outgoingQueueStore.js)
- [desktop-client/src/renderer/services/connectionAdvisor.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/connectionAdvisor.js)
- [desktop-client/src/renderer/services/signalProbe.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/signalProbe.js)
- [desktop-client/src/renderer/services/qrCode.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/qrCode.js)
- [desktop-client/src/renderer/services/qrScanner.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/qrScanner.js)
- [desktop-client/src/renderer/services/transferHistoryStore.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/transferHistoryStore.js)
- [desktop-client/src/renderer/services/dragDropFiles.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/dragDropFiles.js)
- [desktop-client/src/renderer/services/connectionAdvisor.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/connectionAdvisor.test.mjs)
- [desktop-client/src/renderer/services/dragDropFiles.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/dragDropFiles.test.mjs)
- [desktop-client/src/renderer/services/outgoingQueueStore.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/outgoingQueueStore.test.mjs)
- [desktop-client/src/renderer/services/receivedFileStore.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/receivedFileStore.test.mjs)
- [desktop-client/src/renderer/services/signalProbe.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/signalProbe.test.mjs)
- [desktop-client/src/renderer/services/qrCode.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/qrCode.test.mjs)
- [desktop-client/src/renderer/services/transferHistoryStore.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/transferHistoryStore.test.mjs)
- [desktop-client/src/renderer/services/webrtcSession.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/webrtcSession.test.mjs)
- [desktop-client/src/renderer/services/secureChannel.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/secureChannel.js)
- [desktop-client/src/renderer/services/secureChannel.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/src/renderer/services/secureChannel.test.mjs)
- [desktop-client/electron/services/lanDiscoveryService.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/electron/services/lanDiscoveryService.mjs)
- [desktop-client/electron/services/lanSignalServer.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/electron/services/lanSignalServer.mjs)
- [desktop-client/electron/main.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/electron/main.mjs)
- [desktop-client/electron/preload.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/desktop-client/electron/preload.mjs)
- [package.json](/Users/wyl/Documents/GitHub/p2p-nas-transfer/package.json)
- [.npmrc](/Users/wyl/Documents/GitHub/p2p-nas-transfer/.npmrc)
- [android-client/app/src/main/java/com/p2p/transfer/android/MainActivity.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/MainActivity.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/P2PProtocol.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/P2PProtocol.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/ProtocolFormats.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/ProtocolFormats.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalModels.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalModels.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalJsonCodec.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalJsonCodec.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/TransferControlModels.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/TransferControlModels.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/TransferControlJsonCodec.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/TransferControlJsonCodec.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalEndpointResolver.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/protocol/SignalEndpointResolver.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/signaling/SignalingClient.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/signaling/SignalingClient.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferModels.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferModels.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferRuntimeStore.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferRuntimeStore.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferUtils.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/transfer/TransferUtils.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/diagnostics/ConnectionAdvisor.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/diagnostics/ConnectionAdvisor.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/diagnostics/SignalProbeService.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/diagnostics/SignalProbeService.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/crypto/SecureChannel.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/crypto/SecureChannel.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/pairing/PairingDraftAdvisor.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/pairing/PairingDraftAdvisor.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/pairing/PairingInviteResolver.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/pairing/PairingInviteResolver.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanModels.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanModels.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanDiscoveryService.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanDiscoveryService.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanSignalServer.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/lan/LanSignalServer.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/qr/QrCodeBitmapGenerator.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/qr/QrCodeBitmapGenerator.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/webrtc/WebRtcSession.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/webrtc/WebRtcSession.kt)
- [android-client/app/src/main/java/com/p2p/transfer/android/core/room/RoomController.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/main/java/com/p2p/transfer/android/core/room/RoomController.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/diagnostics/ConnectionAdvisorTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/diagnostics/ConnectionAdvisorTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/diagnostics/SignalProbeServiceTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/diagnostics/SignalProbeServiceTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/pairing/PairingDraftAdvisorTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/pairing/PairingDraftAdvisorTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/pairing/PairingInviteResolverTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/pairing/PairingInviteResolverTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/ProtocolFormatsTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/ProtocolFormatsTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/SignalJsonCodecTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/SignalJsonCodecTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/TransferControlJsonCodecTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/TransferControlJsonCodecTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/SignalEndpointResolverTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/protocol/SignalEndpointResolverTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/crypto/SecureChannelTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/crypto/SecureChannelTest.kt)
- [android-client/app/src/test/java/com/p2p/transfer/android/core/transfer/TransferUtilsTest.kt](/Users/wyl/Documents/GitHub/p2p-nas-transfer/android-client/app/src/test/java/com/p2p/transfer/android/core/transfer/TransferUtilsTest.kt)
- [ios-client/Package.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Package.swift)
- [ios-client/project.yml](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/project.yml)
- [ios-client/Sources/P2PTransferCore/LAN/LanModels.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/LAN/LanModels.swift)
- [ios-client/Sources/P2PTransferCore/LAN/LanDiscoveryService.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/LAN/LanDiscoveryService.swift)
- [ios-client/Sources/P2PTransferCore/LAN/LanSignalServer.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/LAN/LanSignalServer.swift)
- [ios-client/Sources/P2PTransferCore/Room/RoomController.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Room/RoomController.swift)
- [ios-client/Sources/P2PTransferCore/WebRTC/WebRTCSession.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/WebRTC/WebRTCSession.swift)
- [ios-client/Sources/P2PTransferCore/Signaling/SignalingClient.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Signaling/SignalingClient.swift)
- [ios-client/Sources/P2PTransferCore/Crypto/SecureChannel.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Crypto/SecureChannel.swift)
- [ios-client/Sources/P2PTransferCore/Diagnostics/SignalProbeService.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Diagnostics/SignalProbeService.swift)
- [ios-client/Sources/P2PTransferCore/Transfer/TransferRuntimeStore.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Transfer/TransferRuntimeStore.swift)
- [ios-client/Sources/P2PTransferCore/Sharing/SharedImportStore.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferCore/Sharing/SharedImportStore.swift)
- [ios-client/Sources/P2PTransferiOSApp/ContentView.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferiOSApp/ContentView.swift)
- [ios-client/Sources/P2PTransferShareExtension/ShareViewController.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Sources/P2PTransferShareExtension/ShareViewController.swift)
- [ios-client/ShareExtension-Info.plist](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/ShareExtension-Info.plist)
- [ios-client/P2PTransferiOS.entitlements](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/P2PTransferiOS.entitlements)
- [ios-client/P2PTransferShareExtension.entitlements](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/P2PTransferShareExtension.entitlements)
- [ios-client/Tests/P2PTransferCoreTests/ProtocolFormatsTests.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Tests/P2PTransferCoreTests/ProtocolFormatsTests.swift)
- [ios-client/Tests/P2PTransferCoreTests/SecureChannelTests.swift](/Users/wyl/Documents/GitHub/p2p-nas-transfer/ios-client/Tests/P2PTransferCoreTests/SecureChannelTests.swift)

### 共享协议

- [packages/shared-protocol/src/index.js](/Users/wyl/Documents/GitHub/p2p-nas-transfer/packages/shared-protocol/src/index.js)
- [packages/shared-protocol/test/protocol.test.mjs](/Users/wyl/Documents/GitHub/p2p-nas-transfer/packages/shared-protocol/test/protocol.test.mjs)
- [signal-server/cmd/server/main.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/cmd/server/main.go)
- [signal-server/internal/protocol/messages.go](/Users/wyl/Documents/GitHub/p2p-nas-transfer/signal-server/internal/protocol/messages.go)

## 5. 已验证结果

- `pnpm test`：通过（共 `44` 项测试，含共享协议、文件传输、拖拽目录解析、邀请串、二维码生成、局域网短时配对会话、发送队列恢复、已接收文件缓存、连接诊断解析、信令服务自检、连接分析建议与加密通道测试；本轮新增轻量 NAS 协议代码后仍通过）
- `pnpm --filter desktop-client build`：通过
- `cd ios-client && swift build`：通过（本轮已覆盖新增的轻量 NAS 协议 / RoomController 扩展，以及既有 iOS Runtime Store、接收中间态跨重启续传、Shared Import Store 与恢复链路代码；Swift Package Core 仍可编译）
- `cd ios-client && swift test`：未通过，原因仍是当前环境 `xcrun` / XCTest 路径不可用，不是本轮 Swift 代码语法报错
- `cd android-client && JAVA_HOME=... ./gradlew --version`：通过（已确认仓库内 `Gradle Wrapper 8.7` 可执行）
- `cd android-client && JAVA_HOME=... ./gradlew help`：通过（已确认 `AGP 8.6.1 + Gradle 8.7 + JDK 17` 组合可进入配置阶段）
- `electron` 二进制：已通过项目内镜像与定向安装脚本补齐，`electron/dist` 与 `path.txt` 已生成
- `go build ./...`：历史验证通过；本轮未能在当前终端重跑，原因是当前环境 `PATH` 中不存在 `go` 命令
- 本地启动信令服务后 `curl http://127.0.0.1:18080/health`：通过
- 多文件顺序传输界面、失败重试、接收后原生保存按钮：已完成代码接入，待 Electron 宿主联调
- LAN 握手超时、P2P 直连超时、ICE/连接失败提示卡：已完成代码接入，待 Electron 宿主联调
- 会话内断开重连后的续传协商代码：已完成接入，待 Electron 宿主联调
- 大文件发送窗口节流、chunk 级状态展示：已完成代码接入，待 Electron 宿主联调
- LAN 状态摘要卡、最近刷新时间、空状态排查提示：已完成代码接入，待 Electron 宿主联调
- IndexedDB 分片持久化、跨重启恢复已收进度：已完成代码接入，待 Electron 宿主联调
- 批量任务队列状态、失败重试、已完成清理：已完成代码接入，待 Electron 宿主联调
- 主界面中文文案、连接状态徽标、队列/传输状态中文化：已完成代码接入，待 Electron 宿主联调
- Element Plus 按需注册、Vite 拆包后构建无超大 JS chunk 告警：已完成验证
- 文件夹批量选择、`relativePath` 续传指纹、目录内同名文件区分：已完成代码接入，待 Electron 宿主联调
- 已接收文件批量导出、目录结构恢复、重名自动避让：已完成代码接入，待 Electron 宿主联调
- 拖拽单文件/多文件/文件夹入队、目录递归展开、窗口级默认拖放拦截：已完成代码与单测接入，待 Electron 宿主联调
- `ECDH P-256 + HKDF + AES-256-GCM` 文件分片加密、会话密钥握手状态展示：已完成代码与单测接入，待 Electron 宿主联调
- 房间号复制、邀请串复制、粘贴邀请串直接加入：已完成代码与单测接入，待 Electron 宿主联调
- 桌面端二维码展示、摄像头扫码、二维码图片识别与识别后自动加入：已完成代码与单测接入，待 Electron 宿主联调
- 房间过期时间展示、过期房间清理、第二设备离开后自动关闭房间、空闲房间主动过期通知：代码已完成；待服务端重新编译与宿主联调验证
- LAN 短时配对 token / 4 位配对码、过期拒绝、连接后自动刷新与渲染层状态同步：代码与协议单测已完成；待 Electron 宿主联调验证
- 应用重启后的未完成发送队列恢复、本地源文件路径回读与重新排队发送：代码与单测已完成；待 Electron 宿主联调验证
- 应用重启后的本地传输记录恢复、清空记录、已保存路径回写：代码与单测已完成；待 Electron 宿主联调验证
- 应用重启后的最近已接收文件懒恢复、再次导出、孤立缓存清理与 `256 MB` 单文件缓存上限：代码与单测已完成；待 Electron 宿主联调验证
- WebRTC 已选 candidate pair、host/srflx/relay 候选类型、地址、协议、RTT、流量与缓冲区诊断展示及摘要复制：代码与单测已完成；待 Electron 宿主联调验证
- WebRTC 在未选中 candidate pair 时的本地/远端候选类型观测、连接分析卡与用户可执行排障建议：代码与单测已完成；待 Electron 宿主联调验证
- 客户端内 `/health`、`/version`、`/ice-config` 信令自检、版本/STUN 展示与结果复制：代码与单测已完成；待 Electron 宿主联调验证
- Go 信令服务 `/version`：代码已完成；本轮因当前终端缺少 `go` 命令，未重跑编译验证
- Android 工程骨架、邀请串/房间码工具、局域网配对会话、信令端点推导、控制消息模型、传输工具、连接分析器、Kotlin 版 `ECDH P-256 + HKDF + AES-GCM`、二维码展示/扫码导入/配对参数解析 UI、信令自检服务、配对草稿状态层、WebSocket 信令 client、room create/join 状态机、WebRTC 会话包装、文件选择发送、最近接收文件导出、manifest/resume/chunk/complete 单文件收发流，以及本轮新增的 UDP 局域网发现 / 本地 HTTP 信令入口 / 配对口令轮换 / 附近设备点选直连 UI / 多文件串行发送队列 / 发送队列跨重启恢复 / 本地历史恢复 / 最近接收文件缓存恢复 / 断线回队列重连继续发送 / 接收中间态跨重启续传 / 系统分享导入待发送区 / `ACTION_SEND` / `ACTION_SEND_MULTIPLE` / `p2p://` 深链拉起 / `Gradle Wrapper` / `AGP 8.6.1` / `buildTools 35.0.0`：代码已补齐；`./gradlew --version` 与 `./gradlew help` 已通过，`./gradlew testDebugUnitTest` 当前阻塞在本机 Android 35 平台包安装流程，尚未完成单测执行
- iOS Swift Package Core、协议编解码、信令自检、Pairing Draft、CryptoKit 安全通道、WebRTC 桥接层、RoomController，以及本轮新增的接收中间态跨重启续传 / Shared Import Store / `p2p://` 深链打开：`swift build` 已通过；iOS App 层的 SwiftUI 相机扫码、二维码图片识别、分享扩展 target 与共享导入区代码已补齐，但当前环境未执行 `xcodebuild` 或真机编译验证；`swift test` 受当前 Command Line Tools 下 XCTest 路径缺失影响未能执行

## 6. 当前阻塞与风险

### 阻塞 1：Android WebRTC 依赖坐标当前无法从现有仓库解析

现象：

- 带上 `JAVA_HOME=/Users/wyl/Library/Java/JavaVirtualMachines/corretto-17.0.17/Contents/Home` 后，Gradle 已能进入 `:app:checkDebugAarMetadata`
- 但 `./gradlew testDebugUnitTest --tests "com.p2p.transfer.android.core.protocol.TransferControlJsonCodecTest"` 当前失败在 `Could not find org.webrtc:google-webrtc:1.0.32006`
- 当前仓库配置的 `google()` 与 `mavenCentral()` 中都没有这个历史坐标

影响：

- 不影响继续写 Android 侧协议、UI 和状态层代码
- 会影响 Android 端 Kotlin 编译、单测执行与后续真机 APK 收口

处理方式：

- 后续需要切到一个当前仍可解析的 WebRTC Android 坐标或额外仓库，再继续 Android 宿主编译验证

### 阻塞 2：Android 35 平台包本机安装未完成

现象：

- 仓库内 `gradlew` / `gradle-wrapper` 已补齐，`./gradlew --version`、`./gradlew help` 均已通过
- Android 工程已对齐到 `AGP 8.6.1 + Gradle 8.7 + JDK 17 + buildTools 35.0.0`
- 当前环境里的 `/Users/wyl/Library/Android/sdk/platforms/android-35` 仍处于 `.installer` 中间态，`./gradlew testDebugUnitTest` 会停在 `Preparing "Install Android SDK Platform 35 (revision 2)"`，尚未真正进入测试执行

影响：

- 不影响继续写 Android 协议、信令、状态层与宿主入口代码
- 会影响“Android 端本地单测执行、APK 级编译验证和真机联调”

处理方式：

- 后续需要把本机 `Android SDK Platform 35` 安装完成，再重跑 `./gradlew testDebugUnitTest`

### 风险 3：MVP 不做 TURN

影响：

- 对称 NAT、部分校园网、部分蜂窝网的跨网直连会失败
- 当前新增的轻量 NAS 模式首版不包含真流式视频、字节范围预取和后台自动同步；本轮目标仅是“远端目录浏览 + 主动拉取文件”

结论：

- 这是已接受的 MVP 边界，不是当前开发 bug

## 7. 下一步开发顺序

下一优先级按这个顺序走：

1. 轻量 NAS 模式首版
   - 共享协议新增目录浏览 / 拉取消息
   - 桌面端共享目录选择、目录枚举与文件拉取响应
   - 桌面端 / Android / iOS 远端目录浏览与主动拉取 UI
2. Android / iOS 宿主编译与真机联调
   - 修正 Android WebRTC 依赖坐标 / 仓库来源，并补 Android 构建工具链
   - 执行 iOS App / Share Extension 宿主编译与扫码、分享入口真机验证
3. 宿主联调后置执行
   - Electron 宿主联调
   - Android / iOS 编译与真机联调
4. 发布前体验收口补强
   - 安装包验证
   - 剩余错误提示补齐

## 8. 维护规则

后续每完成一个阶段，至少同步更新两份文档：

- 方案 / 计划文档：`docs/p2p-cross-platform-prd.md`
- 开发进度文档：`docs/development-progress.md`

其中：

- `p2p-cross-platform-prd.md` 需要同步能力边界、协议字段、阶段目标与交付口径
- `development-progress.md` 需要同步模块进度、已验证结果、当前阻塞与下一步顺序

更新 `development-progress.md` 时，至少检查并同步这份文档的三部分：

- 模块进度
- 已验证结果
- 下一步开发顺序

## 9. 简短结论

当前代码状态不是“空壳文档项目”，已经进入可持续开发阶段。

更准确地说：

- 连接与信令底座已搭好
- 桌面端交互骨架已搭好
- 下一步重点是在不破坏现有互传的前提下，把“能稳定传文件”扩展到“能浏览共享目录并主动拉取文件”
