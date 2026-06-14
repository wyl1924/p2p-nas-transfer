package server

import (
	"crypto/rand"
	"errors"
	"fmt"
	"math/big"
	"sync"
	"time"

	"github.com/wyl/p2p/signal-server/internal/protocol"
	"github.com/wyl/p2p/signal-server/internal/ws"
)

var (
	ErrClientAlreadyInRoom = errors.New("client is already in a room")
	ErrRoomNotFound        = errors.New("room does not exist")
	ErrRoomFull            = errors.New("room is full")
	ErrRoomExpired         = errors.New("room has expired")
	ErrPeerNotConnected    = errors.New("peer is not connected")
)

type Client struct {
	ID     string
	RoomID string
	Conn   *ws.Conn
	mu     sync.Mutex
}

func (c *Client) Send(message protocol.OutgoingEnvelope) error {
	c.mu.Lock()
	defer c.mu.Unlock()

	return c.Conn.WriteJSON(message)
}

type Room struct {
	ID         string
	Host       *Client
	Guest      *Client
	CreatedAt  time.Time
	ExpiresAt  time.Time
	GuestJoined bool
}

type RemoveResult struct {
	Peer       *Client
	RoomID     string
	RoomClosed bool
}

type ExpiredRoomResult struct {
	Host   *Client
	RoomID string
}

type Hub struct {
	mu         sync.RWMutex
	rooms      map[string]*Room
	iceServers []protocol.ICEServer
	roomTTL    time.Duration
}

func NewHub(iceServers []protocol.ICEServer, roomTTL time.Duration) *Hub {
	return &Hub{
		rooms:      make(map[string]*Room),
		iceServers: iceServers,
		roomTTL:    roomTTL,
	}
}

func (h *Hub) ICEServers() []protocol.ICEServer {
	h.mu.RLock()
	defer h.mu.RUnlock()

	servers := make([]protocol.ICEServer, len(h.iceServers))
	copy(servers, h.iceServers)

	return servers
}

func (h *Hub) CreateRoom(client *Client) (string, time.Time, error) {
	h.mu.Lock()
	defer h.mu.Unlock()

	if client.RoomID != "" {
		return "", time.Time{}, fmt.Errorf("%w: %s", ErrClientAlreadyInRoom, client.RoomID)
	}

	for i := 0; i < 10; i++ {
		roomID, err := generateRoomID()
		if err != nil {
			return "", time.Time{}, err
		}

		if _, exists := h.rooms[roomID]; exists {
			continue
		}

		now := time.Now()
		expiresAt := now.Add(h.roomTTL)
		client.RoomID = roomID
		h.rooms[roomID] = &Room{
			ID:        roomID,
			Host:      client,
			CreatedAt: now,
			ExpiresAt: expiresAt,
		}

		return roomID, expiresAt, nil
	}

	return "", time.Time{}, fmt.Errorf("unable to allocate room id")
}

func (h *Hub) JoinRoom(roomID string, client *Client) (*Client, time.Time, error) {
	h.mu.Lock()
	defer h.mu.Unlock()

	if client.RoomID != "" {
		return nil, time.Time{}, fmt.Errorf("%w: %s", ErrClientAlreadyInRoom, client.RoomID)
	}

	room, exists := h.rooms[roomID]
	if !exists {
		return nil, time.Time{}, fmt.Errorf("%w: %s", ErrRoomNotFound, roomID)
	}

	if h.roomExpiredLocked(room, time.Now()) {
		h.closeRoomLocked(room)
		return nil, time.Time{}, fmt.Errorf("%w: %s", ErrRoomExpired, roomID)
	}

	if room.Guest != nil {
		return nil, time.Time{}, fmt.Errorf("%w: %s", ErrRoomFull, roomID)
	}

	client.RoomID = roomID
	room.Guest = client
	room.GuestJoined = true

	return room.Host, room.ExpiresAt, nil
}

func (h *Hub) RelayToPeer(sender *Client, message protocol.OutgoingEnvelope) error {
	h.mu.Lock()
	room, peer := h.peerLocked(sender)
	if room != nil && h.roomExpiredLocked(room, time.Now()) {
		h.closeRoomLocked(room)
		h.mu.Unlock()
		return fmt.Errorf("%w: %s", ErrRoomExpired, room.ID)
	}
	h.mu.Unlock()

	if peer == nil {
		return ErrPeerNotConnected
	}

	return peer.Send(message)
}

func (h *Hub) Remove(client *Client) RemoveResult {
	h.mu.Lock()
	defer h.mu.Unlock()

	if client.RoomID == "" {
		return RemoveResult{}
	}

	room, exists := h.rooms[client.RoomID]
	if !exists {
		client.RoomID = ""
		return RemoveResult{}
	}

	if room.Host == client {
		result := RemoveResult{
			Peer:       room.Guest,
			RoomID:     room.ID,
			RoomClosed: true,
		}
		h.closeRoomLocked(room)

		return result
	}

	if room.Guest == client {
		result := RemoveResult{
			Peer:       room.Host,
			RoomID:     room.ID,
			RoomClosed: true,
		}
		h.closeRoomLocked(room)

		return result
	}

	return RemoveResult{}
}

func (h *Hub) ExpireIdleRooms(now time.Time) []ExpiredRoomResult {
	h.mu.Lock()
	defer h.mu.Unlock()

	results := make([]ExpiredRoomResult, 0)

	for _, room := range h.rooms {
		if room == nil || room.Guest != nil || !h.roomExpiredLocked(room, now) {
			continue
		}

		if room.Host != nil {
			results = append(results, ExpiredRoomResult{
				Host:   room.Host,
				RoomID: room.ID,
			})
		}

		h.closeRoomLocked(room)
	}

	return results
}

func (h *Hub) peerLocked(client *Client) (*Room, *Client) {
	room, exists := h.rooms[client.RoomID]
	if !exists {
		return nil, nil
	}

	if room.Host == client {
		return room, room.Guest
	}

	if room.Guest == client {
		return room, room.Host
	}

	return nil, nil
}

func (h *Hub) roomExpiredLocked(room *Room, now time.Time) bool {
	if room == nil {
		return false
	}

	return !room.ExpiresAt.IsZero() && !room.ExpiresAt.After(now)
}

func (h *Hub) closeRoomLocked(room *Room) {
	if room == nil {
		return
	}

	if room.Host != nil {
		room.Host.RoomID = ""
	}

	if room.Guest != nil {
		room.Guest.RoomID = ""
	}

	delete(h.rooms, room.ID)
}

func generateRoomID() (string, error) {
	max := big.NewInt(1000000)
	value, err := rand.Int(rand.Reader, max)
	if err != nil {
		return "", err
	}

	return fmt.Sprintf("%06d", value.Int64()), nil
}
