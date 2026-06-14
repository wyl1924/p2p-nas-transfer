import Foundation

struct ConnectionDiagnosticsSnapshot: Equatable {
    var route: String = "unknown"
    var localCandidateType: String = ""
    var remoteCandidateType: String = ""
    var observedLocalCandidateTypes: [String] = []
    var observedRemoteCandidateTypes: [String] = []
}

struct ConnectionAdvisorInput: Equatable {
    var connectionType: String = "idle"
    var connectionState: String = "idle"
    var iceState: String = "new"
    var channelReady: Bool = false
    var secureChannelReady: Bool = false
    var signalingConnected: Bool = false
    var activeRoomCode: String = ""
    var activeRoomExpired: Bool = false
    var currentIceServers: [IceServer] = []
    var connectionDiagnostics: ConnectionDiagnosticsSnapshot = .init()
    var signalProbe: SignalProbeSnapshot = .init()
}

struct ConnectionAdvisorResult: Equatable {
    var level: String = "neutral"
    var title: String = "准备就绪"
    var summary: String = "先创建房间或加入房间，进入直连阶段。"
    var recommendations: [String] = []
}

enum ConnectionAdvisor {
    static func analyze(_ input: ConnectionAdvisorInput = .init()) -> ConnectionAdvisorResult {
        if input.connectionDiagnostics.route == "lan_host" && input.secureChannelReady {
            return ConnectionAdvisorResult(
                level: "success",
                title: "局域网直连已打通",
                summary: "当前已选中 host↔host 路径，文件会在同 WiFi 设备间直传，不依赖服务端。",
                recommendations: [
                    "现在可以直接发送文件。",
                    "如果速度异常，优先检查本机防火墙和路由器 AP 隔离。"
                ]
            )
        }

        if input.connectionDiagnostics.route == "public_p2p" && input.secureChannelReady {
            return ConnectionAdvisorResult(
                level: "success",
                title: "公网 P2P 已直连",
                summary: "当前已选中公网打洞后的候选对，文件会直接在两台设备之间传输。",
                recommendations: [
                    "现在可以开始传文件，服务端只负责握手。",
                    "如果后面再次失败，优先保留这份诊断摘要用于定位网络边界。"
                ]
            )
        }

        if input.channelReady && !input.secureChannelReady {
            return ConnectionAdvisorResult(
                level: "info",
                title: "通道已开，正在完成加密握手",
                summary: "WebRTC DataChannel 已打开，但应用层端到端加密还没有进入就绪态。",
                recommendations: [
                    "先等待端到端加密握手完成，再开始发送文件。",
                    "如果长时间停在这里，检查对端是否已离开房间。"
                ]
            )
        }

        if input.signalProbe.checkedAt > 0 && !input.signalProbe.reachable {
            return ConnectionAdvisorResult(
                level: "error",
                title: "信令服务当前不可达",
                summary: "客户端对 /health、/version 或 /ice-config 的检查没有通过，跨网 P2P 连接前置条件不足。",
                recommendations: [
                    "先检查信令地址、端口和防火墙。",
                    "如果两台设备在同一 WiFi，后续可切换到局域网直连。"
                ]
            )
        }

        if input.connectionState == "connecting" || input.iceState == "checking" {
            return ConnectionAdvisorResult(
                level: "info",
                title: "正在协商直连路径",
                summary: "客户端正在交换 SDP/ICE 并尝试选择可用的候选对，这一阶段还不能判定最终是否成功。",
                recommendations: [
                    "先等待 ICE 候选协商结束，再判断是否真的失败。",
                    "如果长时间不进入已连接态，再刷新一次连接诊断与信令自检。"
                ]
            )
        }

        return ConnectionAdvisorResult()
    }
}
