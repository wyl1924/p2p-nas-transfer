import Foundation

struct PairingDraftInput: Equatable {
    var signalURL: String = ""
    var roomID: String = ""
    var invitePayload: String = ""
    var signalProbe: SignalProbeSnapshot = .init()
}

struct PairingDraftAdvice: Equatable {
    var level: String = "neutral"
    var title: String = "准备配对"
    var summary: String = "先输入房间号或导入邀请串，再继续检查信令服务。"
    var nextActions: [String] = []
}

enum PairingDraftAdvisor {
    static func analyze(_ input: PairingDraftInput = .init()) -> PairingDraftAdvice {
        let signalURL = ProtocolFormats.normalizeSignalURL(input.signalURL)
        let roomID = ProtocolFormats.normalizeRoomCode(input.roomID)
        let invitePayload = input.invitePayload.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasRoomCode = !roomID.isEmpty
        let roomCodeValid = ProtocolFormats.isValidRoomCode(roomID)
        let hasSignalURL = !signalURL.isEmpty
        let signalChecked = input.signalProbe.checkedAt > 0
        let signalReachable = signalChecked && input.signalProbe.reachable

        if !hasRoomCode && invitePayload.isEmpty {
            return PairingDraftAdvice(
                title: "等待配对目标",
                summary: "当前还没有房间号或邀请串，先生成二维码、扫码导入，或手动输入 6 位房间号。",
                nextActions: [
                    "如需给其他设备扫码，先填写房间号和信令地址并生成二维码。",
                    "如需加入另一台设备，先扫码或粘贴邀请串。"
                ]
            )
        }

        if hasRoomCode && !roomCodeValid {
            return PairingDraftAdvice(
                level: "warning",
                title: "房间号格式不对",
                summary: "房间号必须是严格的 6 位数字，否则后续信令和建连都不会继续。",
                nextActions: [
                    "检查是否少了一位或混入了空格。",
                    "如果来自二维码，优先使用完整邀请串重新导入。"
                ]
            )
        }

        if !hasSignalURL {
            return PairingDraftAdvice(
                level: "warning",
                title: "还没有可用的信令地址",
                summary: "当前已经有房间信息，但缺少信令地址，后续无法执行房间创建、加入或信令自检。",
                nextActions: [
                    "先填写 ws:// 或 wss:// 信令地址。",
                    "如果这是扫描结果，确认二维码里是否包含完整邀请串而不只是 6 位房间号。"
                ]
            )
        }

        if signalChecked && !signalReachable {
            return PairingDraftAdvice(
                level: "warning",
                title: "配对参数齐了，但信令服务还不可用",
                summary: "当前房间号和信令地址都已具备，不过最近一次自检没有通过，直接进入跨网配对成功率会很低。",
                nextActions: [
                    "先修复信令地址、端口、反向代理或防火墙，再重试检查。",
                    "如果两台设备在同一 WiFi，也可以后续切换到局域网直连模式。"
                ]
            )
        }

        if signalReachable && input.signalProbe.iceConfig.ok {
            return PairingDraftAdvice(
                level: "success",
                title: "配对参数已基本就绪",
                summary: "房间号、信令地址和 ICE 配置都已经可用，后续接入 WebRTC 建连层后可直接复用当前结果。",
                nextActions: [
                    "当前可继续接 room create/join 和 WebRTC DataChannel 主链路。",
                    "如需给其他设备扫码，可直接展示当前邀请二维码。"
                ]
            )
        }

        if signalChecked && signalReachable && !input.signalProbe.iceConfig.ok {
            return PairingDraftAdvice(
                level: "info",
                title: "信令可达，仍建议补齐 ICE 配置",
                summary: "当前健康检查与版本接口能通，但 ICE 配置还不完整，后续跨网打洞成功率会受影响。",
                nextActions: [
                    "继续检查 /ice-config 返回值。",
                    "优先保证至少有一条可用的 STUN 地址。"
                ]
            )
        }

        return PairingDraftAdvice(
            level: "info",
            title: "配对草稿已具备，建议先做一次信令自检",
            summary: "当前房间号和信令地址看起来已经可用，但还没有最新的自检结果，无法判断后续跨网配对是否能顺利继续。",
            nextActions: [
                "点击检查信令服务，确认 /health、/version 和 /ice-config。",
                "如果后面要接入 room create/join，可直接复用当前配对草稿。"
            ]
        )
    }
}
