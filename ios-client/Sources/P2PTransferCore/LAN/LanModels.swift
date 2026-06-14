import Foundation

struct LanDiscoveredPeer: Equatable, Identifiable {
    let peerID: String
    let deviceName: String
    let signalPort: Int
    let pairingToken: String
    let pairingCode: String
    let expiresAt: Int64
    let address: String
    let lastSeenAt: Int64

    var id: String { peerID }
}

struct LanReceiverState: Equatable {
    var active: Bool = false
    var signalPort: Int? = nil
    var pairingCode: String = "----"
    var expiresAt: Int64 = 0
}

struct LanOfferPayload: Equatable {
    let requestID: String
    let type: String
    let sdp: String
    let fromPeerID: String
    let fromDeviceName: String
}

struct LanOfferRequest: Equatable {
    let requestID: String
    let offer: LanOfferPayload
    let remoteAddress: String
}
