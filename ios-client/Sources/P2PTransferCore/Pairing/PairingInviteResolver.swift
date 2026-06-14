import Foundation

struct JoinTarget: Equatable {
    let roomID: String
    let signalURL: String
    let inviteMode: Bool
}

enum PairingInviteResolver {
    static func resolve(rawValue: String?, currentSignalURL: String?) throws -> JoinTarget {
        let raw = (rawValue ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        let normalizedSignalURL = ProtocolFormats.normalizeSignalURL(currentSignalURL)

        if raw.isEmpty {
            return JoinTarget(roomID: "", signalURL: normalizedSignalURL, inviteMode: false)
        }

        if ProtocolFormats.isValidRoomCode(raw) {
            return JoinTarget(
                roomID: ProtocolFormats.normalizeRoomCode(raw),
                signalURL: normalizedSignalURL,
                inviteMode: false
            )
        }

        let invite = try ProtocolFormats.parseRoomInvitePayload(raw)
        return JoinTarget(
            roomID: invite.roomID,
            signalURL: ProtocolFormats.normalizeSignalURL(invite.signalURL.isEmpty ? normalizedSignalURL : invite.signalURL),
            inviteMode: true
        )
    }
}
