package main

import (
	"encoding/json"
	"log"
	"net/http"
	"os"
	"time"

	"github.com/wyl/p2p/signal-server/internal/config"
	"github.com/wyl/p2p/signal-server/internal/protocol"
	"github.com/wyl/p2p/signal-server/internal/server"
)

var version = "dev"

func main() {
	cfg := config.Load()
	logger := log.New(os.Stdout, "[signal-server] ", log.LstdFlags|log.Lmsgprefix)
	hub := server.NewHub(cfg.ICEServers, cfg.RoomTTL)
	handler := server.NewHandler(hub, logger)
	startRoomExpiryLoop(hub, logger)

	mux := http.NewServeMux()
	mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, protocol.HealthResponse{Status: "ok"})
	})
	mux.HandleFunc("/version", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, protocol.VersionResponse{Version: version})
	})
	mux.HandleFunc("/ice-config", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, protocol.ICEConfigResponse{ICEServers: cfg.ICEServers})
	})
	mux.HandleFunc("/ws", handler.ServeWS)

	logger.Printf("listening on %s", cfg.ListenAddr)
	if err := http.ListenAndServe(cfg.ListenAddr, withCORS(mux)); err != nil {
		logger.Fatalf("server stopped: %v", err)
	}
}

func writeJSON(w http.ResponseWriter, statusCode int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(statusCode)
	_ = json.NewEncoder(w).Encode(value)
}

func withCORS(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Access-Control-Allow-Origin", "*")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type, X-Client-Id")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, OPTIONS")

		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}

		next.ServeHTTP(w, r)
	})
}

func startRoomExpiryLoop(hub *server.Hub, logger *log.Logger) {
	ticker := time.NewTicker(5 * time.Second)

	go func() {
		defer ticker.Stop()

		for range ticker.C {
			for _, expiredRoom := range hub.ExpireIdleRooms(time.Now()) {
				if expiredRoom.Host == nil {
					continue
				}

				if err := expiredRoom.Host.Send(protocol.OutgoingEnvelope{
					Type: protocol.MessageError,
					Payload: protocol.ErrorPayload{
						Code:    "room_expired",
						Message: "room expired before another device joined",
					},
				}); err != nil {
					logger.Printf("notify expired room %s failed: %v", expiredRoom.RoomID, err)
				}
			}
		}
	}()
}
