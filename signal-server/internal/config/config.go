package config

import (
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/wyl/p2p/signal-server/internal/protocol"
)

type Config struct {
	ListenAddr string
	ICEServers []protocol.ICEServer
	RoomTTL    time.Duration
}

func Load() Config {
	addr := strings.TrimSpace(os.Getenv("SIGNAL_ADDR"))
	if addr == "" {
		addr = ":8080"
	}

	rawSTUN := strings.TrimSpace(os.Getenv("ICE_STUN_URLS"))
	if rawSTUN == "" {
		rawSTUN = "stun:stun.l.google.com:19302"
	}

	roomTTL := 10 * time.Minute
	if rawRoomTTL := strings.TrimSpace(os.Getenv("ROOM_TTL_MINUTES")); rawRoomTTL != "" {
		if minutes, err := strconv.Atoi(rawRoomTTL); err == nil && minutes > 0 {
			roomTTL = time.Duration(minutes) * time.Minute
		}
	}

	urls := make([]string, 0)
	for _, item := range strings.Split(rawSTUN, ",") {
		value := strings.TrimSpace(item)
		if value != "" {
			urls = append(urls, value)
		}
	}

	return Config{
		ListenAddr: addr,
		RoomTTL:    roomTTL,
		ICEServers: []protocol.ICEServer{
			{URLs: urls},
		},
	}
}
