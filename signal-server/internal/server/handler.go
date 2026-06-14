package server

import (
	"crypto/rand"
	"encoding/hex"
	"errors"
	"io"
	"log"
	"net/http"

	"github.com/wyl/p2p/signal-server/internal/protocol"
	"github.com/wyl/p2p/signal-server/internal/ws"
)

type Handler struct {
	hub    *Hub
	logger *log.Logger
}

func NewHandler(hub *Hub, logger *log.Logger) *Handler {
	return &Handler{
		hub:    hub,
		logger: logger,
	}
}

func (h *Handler) ServeWS(w http.ResponseWriter, r *http.Request) {
	conn, err := ws.Accept(w, r)
	if err != nil {
		h.logger.Printf("websocket upgrade failed: %v", err)
		return
	}

	client := &Client{
		ID:   r.Header.Get("X-Client-Id"),
		Conn: conn,
	}
	if client.ID == "" {
		client.ID = generateClientID()
	}

	defer func() {
		result := h.hub.Remove(client)
		if result.Peer != nil {
			_ = result.Peer.Send(protocol.OutgoingEnvelope{
				Type: protocol.MessagePeerLeft,
				Payload: protocol.PeerLeftPayload{
					RoomID:     result.RoomID,
					ClientID:   client.ID,
					RoomClosed: result.RoomClosed,
				},
			})
		}
		_ = conn.Close()
	}()

	for {
		var incoming protocol.IncomingEnvelope
		if err := conn.ReadJSON(&incoming); err != nil {
			if err != io.EOF {
				h.logger.Printf("read message failed from %s: %v", client.ID, err)
			}
			return
		}

		if err := h.handleMessage(client, incoming); err != nil {
			h.logger.Printf("handle message failed from %s: %v", client.ID, err)
			_ = client.Send(protocol.OutgoingEnvelope{
				Type: protocol.MessageError,
				Payload: protocol.ErrorPayload{
					Code:    errorCodeFor(err),
					Message: err.Error(),
				},
			})
		}
	}
}

func (h *Handler) handleMessage(client *Client, incoming protocol.IncomingEnvelope) error {
	switch incoming.Type {
	case protocol.MessagePing:
		return client.Send(protocol.OutgoingEnvelope{Type: protocol.MessagePong, Payload: map[string]string{"status": "ok"}})
	case protocol.MessageCreateRoom:
		roomID, expiresAt, err := h.hub.CreateRoom(client)
		if err != nil {
			return err
		}

		return client.Send(protocol.OutgoingEnvelope{
			Type: protocol.MessageRoomCreated,
			Payload: protocol.RoomCreatedPayload{
				RoomID:     roomID,
				ClientID:   client.ID,
				ICEServers: h.hub.ICEServers(),
				ExpiresAt:  expiresAt.UnixMilli(),
			},
		})
	case protocol.MessageJoinRoom:
		var payload protocol.JoinRoomPayload
		if err := protocol.DecodePayload(incoming.Payload, &payload); err != nil {
			return err
		}

		host, expiresAt, err := h.hub.JoinRoom(payload.RoomID, client)
		if err != nil {
			return err
		}

		if err := client.Send(protocol.OutgoingEnvelope{
			Type: protocol.MessageRoomJoined,
			Payload: protocol.RoomJoinedPayload{
				RoomID:     payload.RoomID,
				ClientID:   client.ID,
				ICEServers: h.hub.ICEServers(),
				ExpiresAt:  expiresAt.UnixMilli(),
			},
		}); err != nil {
			return err
		}

		return host.Send(protocol.OutgoingEnvelope{
			Type: protocol.MessagePeerJoined,
			Payload: protocol.PeerJoinedPayload{
				RoomID:       payload.RoomID,
				PeerClientID: client.ID,
			},
		})
	case protocol.MessageOffer, protocol.MessageAnswer, protocol.MessageICECandidate:
		return h.hub.RelayToPeer(client, protocol.OutgoingEnvelope{
			Type:    incoming.Type,
			Payload: incoming.Payload,
		})
	default:
		return client.Send(protocol.OutgoingEnvelope{
			Type: protocol.MessageError,
			Payload: protocol.ErrorPayload{
				Code:    "unsupported_message",
				Message: "unsupported message type",
			},
		})
	}
}

func errorCodeFor(err error) string {
	switch {
	case errors.Is(err, ErrClientAlreadyInRoom):
		return "client_already_in_room"
	case errors.Is(err, ErrRoomNotFound):
		return "room_not_found"
	case errors.Is(err, ErrRoomFull):
		return "room_full"
	case errors.Is(err, ErrRoomExpired):
		return "room_expired"
	case errors.Is(err, ErrPeerNotConnected):
		return "peer_not_connected"
	default:
		return "bad_request"
	}
}

func generateClientID() string {
	buffer := make([]byte, 8)
	if _, err := rand.Read(buffer); err != nil {
		return "client-unknown"
	}

	return hex.EncodeToString(buffer)
}
