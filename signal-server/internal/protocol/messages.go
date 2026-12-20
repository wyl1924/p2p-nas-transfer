package protocol

import "encoding/json"

type MessageType string

const (
	MessageCreateRoom   MessageType = "create_room"
	MessageRoomCreated  MessageType = "room_created"
	MessageJoinRoom     MessageType = "join_room"
	MessageRoomJoined   MessageType = "room_joined"
	MessagePeerJoined   MessageType = "peer_joined"
	MessageOffer        MessageType = "offer"
	MessageAnswer       MessageType = "answer"
	MessageICECandidate MessageType = "ice_candidate"
	MessagePeerLeft     MessageType = "peer_left"
	MessageError        MessageType = "error"
	MessagePing         MessageType = "ping"
	MessagePong         MessageType = "pong"
)

type IncomingEnvelope struct {
	Type    MessageType     `json:"type"`
	Payload json.RawMessage `json:"payload"`
}

type OutgoingEnvelope struct {
	Type    MessageType `json:"type"`
	Payload any         `json:"payload,omitempty"`
}

type ICEServer struct {
	URLs       []string `json:"urls"`
	Username   string   `json:"username,omitempty"`
	Credential string   `json:"credential,omitempty"`
}

type CreateRoomPayload struct {
	DeviceName string `json:"deviceName,omitempty"`
}

type JoinRoomPayload struct {
	RoomID string `json:"roomId"`
}

type RoomCreatedPayload struct {
	RoomID     string      `json:"roomId"`
	ClientID   string      `json:"clientId"`
	ICEServers []ICEServer `json:"iceServers"`
	ExpiresAt  int64       `json:"expiresAt"`
}

type RoomJoinedPayload struct {
	RoomID     string      `json:"roomId"`
	ClientID   string      `json:"clientId"`
	ICEServers []ICEServer `json:"iceServers"`
	ExpiresAt  int64       `json:"expiresAt"`
}

type PeerJoinedPayload struct {
	RoomID       string `json:"roomId"`
	PeerClientID string `json:"peerClientId"`
}

type PeerLeftPayload struct {
	RoomID     string `json:"roomId"`
	ClientID   string `json:"clientId"`
	RoomClosed bool   `json:"roomClosed"`
}

type ErrorPayload struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type HealthResponse struct {
	Status string `json:"status"`
}

type VersionResponse struct {
	Version string `json:"version"`
}

type ICEConfigResponse struct {
	ICEServers []ICEServer `json:"iceServers"`
}

func DecodePayload(raw json.RawMessage, dest any) error {
	if len(raw) == 0 {
		return nil
	}

	return json.Unmarshal(raw, dest)
}
