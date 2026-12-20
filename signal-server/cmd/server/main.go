package main

import (
	"encoding/json"
	"log"
	"net/http"
	"os"
	"path"
	"path/filepath"
	"strings"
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
	mux.Handle("/", newWebHandler(cfg.WebDistDir))

	if cfg.WebDistDir != "" {
		logger.Printf("serving web UI from %s", cfg.WebDistDir)
	} else {
		logger.Printf("web UI directory not found; set WEB_DIST_DIR or build desktop-client/dist to enable page hosting")
	}

	if cfg.TLSCertFile != "" && cfg.TLSKeyFile != "" {
		logger.Printf("listening with TLS on %s", cfg.ListenAddr)
		if err := http.ListenAndServeTLS(cfg.ListenAddr, cfg.TLSCertFile, cfg.TLSKeyFile, withCORS(mux)); err != nil {
			logger.Fatalf("server stopped: %v", err)
		}
		return
	}

	logger.Printf("listening on %s", cfg.ListenAddr)
	if err := http.ListenAndServe(cfg.ListenAddr, withCORS(mux)); err != nil {
		logger.Fatalf("server stopped: %v", err)
	}
}

func newWebHandler(webDistDir string) http.Handler {
	if webDistDir == "" {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.URL.Path != "/" {
				http.NotFound(w, r)
				return
			}

			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.WriteHeader(http.StatusOK)
			_, _ = w.Write([]byte(`<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><title>墨盒轻传 信令服务</title></head><body style="font-family:sans-serif;padding:32px;line-height:1.6;"><h1>墨盒轻传 信令服务运行中</h1><p>未检测到前端构建目录。请先运行 <code>pnpm build:web</code>，再设置环境变量 <code>WEB_DIST_DIR=../desktop-client/dist</code> 启动即可通过网页访问传输。</p></body></html>`))
		})
	}

	cleanRoot := filepath.Clean(webDistDir)
	indexPath := filepath.Join(cleanRoot, "index.html")
	rootPrefix := cleanRoot + string(os.PathSeparator)

	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}

		cleanURLPath := path.Clean("/" + r.URL.Path)
		relPath := strings.TrimPrefix(cleanURLPath, "/")

		if relPath != "" {
			targetPath := filepath.Join(cleanRoot, filepath.FromSlash(relPath))
			if strings.HasPrefix(targetPath, rootPrefix) {
				if info, err := os.Stat(targetPath); err == nil && !info.IsDir() {
					if strings.HasPrefix(cleanURLPath, "/assets/") {
						w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
					} else {
						w.Header().Set("Cache-Control", "no-cache")
					}
					http.ServeFile(w, r, targetPath)
					return
				}
			}

			if strings.HasPrefix(cleanURLPath, "/assets/") || filepath.Ext(relPath) != "" {
				http.NotFound(w, r)
				return
			}
		}

		w.Header().Set("Cache-Control", "no-cache")
		http.ServeFile(w, r, indexPath)
	})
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
