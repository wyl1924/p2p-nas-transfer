package config

import (
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/wyl/p2p/signal-server/internal/protocol"
)

type Config struct {
	ListenAddr  string
	ICEServers  []protocol.ICEServer
	RoomTTL     time.Duration
	WebDistDir  string
	TLSCertFile string
	TLSKeyFile  string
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

	iceServers := make([]protocol.ICEServer, 0, 2)
	if stunURLs := splitCSV(rawSTUN); len(stunURLs) > 0 {
		iceServers = append(iceServers, protocol.ICEServer{
			URLs: stunURLs,
		})
	}

	if turnURLs := splitCSV(os.Getenv("ICE_TURN_URLS")); len(turnURLs) > 0 {
		iceServers = append(iceServers, protocol.ICEServer{
			URLs:       turnURLs,
			Username:   strings.TrimSpace(os.Getenv("ICE_TURN_USERNAME")),
			Credential: strings.TrimSpace(os.Getenv("ICE_TURN_CREDENTIAL")),
		})
	}

	return Config{
		ListenAddr:  addr,
		RoomTTL:     roomTTL,
		ICEServers:  iceServers,
		WebDistDir:  resolveWebDistDir(strings.TrimSpace(os.Getenv("WEB_DIST_DIR"))),
		TLSCertFile: strings.TrimSpace(os.Getenv("TLS_CERT_FILE")),
		TLSKeyFile:  strings.TrimSpace(os.Getenv("TLS_KEY_FILE")),
	}
}

func splitCSV(raw string) []string {
	urls := make([]string, 0)
	for _, item := range strings.Split(raw, ",") {
		value := strings.TrimSpace(item)
		if value != "" {
			urls = append(urls, value)
		}
	}
	return urls
}

func resolveWebDistDir(explicit string) string {
	candidates := make([]string, 0, 4)
	if explicit != "" {
		candidates = append(candidates, explicit)
	} else {
		candidates = append(candidates, "./web", "../desktop-client/dist", "./desktop-client/dist")
	}

	for _, candidate := range candidates {
		absDir, err := filepath.Abs(candidate)
		if err != nil {
			continue
		}

		indexPath := filepath.Join(absDir, "index.html")
		info, err := os.Stat(indexPath)
		if err == nil && !info.IsDir() {
			return absDir
		}
	}

	return ""
}
