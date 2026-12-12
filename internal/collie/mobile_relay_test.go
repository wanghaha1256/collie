package collie

import (
	"context"
	"crypto/sha256"
	"crypto/subtle"
	"errors"
	"github.com/hashicorp/yamux"
	"io"
	"log"
	"net"
	"net/http"
	"net/http/httptest"
	"net/http/httputil"
	"strings"
	"sync"
	"testing"
	"time"
)

// Legacy jumpbox protocol fixture, kept out of production binaries.
type relayHubSession struct {
	sess    *yamux.Session
	tr      *http.Transport
	proxy   *httputil.ReverseProxy
	hubName string
	since   time.Time
	remote  string
}

// RelayServer is the stateless public jumpbox reverse-tunnel server.
type RelayServer struct {
	secretHash [32]byte
	publicURL  string

	mu  sync.RWMutex
	cur *relayHubSession
}

func NewRelayServer(secret, publicURL string) *RelayServer {
	return &RelayServer{
		secretHash: sha256.Sum256([]byte(strings.TrimSpace(secret))),
		publicURL:  strings.TrimRight(strings.TrimSpace(publicURL), "/"),
	}
}

func (rs *RelayServer) validSecret(got string) bool {
	got = strings.TrimSpace(got)
	if got == "" {
		return false
	}
	h := sha256.Sum256([]byte(got))
	return subtle.ConstantTimeCompare(h[:], rs.secretHash[:]) == 1
}

func (rs *RelayServer) currentSession() *relayHubSession {
	rs.mu.RLock()
	defer rs.mu.RUnlock()
	if rs.cur == nil || rs.cur.sess == nil || rs.cur.sess.IsClosed() {
		return nil
	}
	return rs.cur
}

func (rs *RelayServer) swapSession(next *relayHubSession) {
	rs.mu.Lock()
	old := rs.cur
	rs.cur = next
	rs.mu.Unlock()
	if old != nil {
		if old.tr != nil {
			old.tr.CloseIdleConnections()
		}
		if old.sess != nil {
			_ = old.sess.Close()
		}
	}
}

func (rs *RelayServer) clearSession(target *relayHubSession) {
	rs.mu.Lock()
	if rs.cur == target {
		rs.cur = nil
	}
	rs.mu.Unlock()
}

func (rs *RelayServer) Close() {
	rs.swapSession(nil)
}

func (rs *RelayServer) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /_relay/health", rs.handleHealth)
	mux.HandleFunc("GET /_relay/connect", rs.handleConnect)
	mux.HandleFunc("/", rs.handleForward)
	return mux
}

func (rs *RelayServer) handleHealth(w http.ResponseWriter, r *http.Request) {
	cur := rs.currentSession()
	out := map[string]any{
		"ok":         true,
		"mode":       "relay",
		"version":    version,
		"hub_online": cur != nil,
	}
	if cur != nil {
		out["hub_name"] = cur.hubName
		out["connected_since"] = cur.since
	}
	writeJSON(w, http.StatusOK, out)
}

func (rs *RelayServer) handleConnect(w http.ResponseWriter, r *http.Request) {
	auth := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	if !rs.validSecret(auth) {
		time.Sleep(300 * time.Millisecond)
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "invalid relay secret"})
		return
	}
	if !strings.EqualFold(r.Header.Get("Upgrade"), relayUpgradeHeader) {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "upgrade required"})
		return
	}
	hj, ok := w.(http.Hijacker)
	if !ok {
		writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "hijack unsupported"})
		return
	}
	conn, buf, err := hj.Hijack()
	if err != nil {
		return
	}
	_, _ = buf.WriteString("HTTP/1.1 101 Switching Protocols\r\nUpgrade: " + relayUpgradeHeader + "\r\nConnection: Upgrade\r\n\r\n")
	if err := buf.Flush(); err != nil {
		_ = conn.Close()
		return
	}
	cfg := yamux.DefaultConfig()
	cfg.LogOutput = io.Discard
	cfg.KeepAliveInterval = 15 * time.Second
	cfg.ConnectionWriteTimeout = 10 * time.Second
	sess, err := yamux.Client(&bufConn{Conn: conn, r: buf.Reader}, cfg)
	if err != nil {
		_ = conn.Close()
		return
	}
	hubName := strings.TrimSpace(r.Header.Get("X-Collie-Hub-Name"))
	if hubName == "" {
		hubName = "local-hub"
	}
	tr := &http.Transport{
		DialContext: func(ctx context.Context, _, _ string) (net.Conn, error) {
			return sess.Open()
		},
		MaxIdleConns:          32,
		MaxIdleConnsPerHost:   16,
		IdleConnTimeout:       45 * time.Second,
		ResponseHeaderTimeout: 0, // SSE streams stay open indefinitely
		ExpectContinueTimeout: 1 * time.Second,
	}
	rp := &httputil.ReverseProxy{
		Transport:     tr,
		FlushInterval: -1, // flush SSE & chunked responses immediately
		Rewrite: func(pr *httputil.ProxyRequest) {
			pr.Out.URL.Scheme = "http"
			pr.Out.URL.Host = pr.In.Host
			if pr.Out.URL.Host == "" {
				pr.Out.URL.Host = "collie-hub"
			}
			pr.Out.Host = pr.In.Host
			if pr.In.TLS != nil && pr.In.Header.Get("X-Forwarded-Proto") == "" {
				pr.Out.Header.Set("X-Forwarded-Proto", "https")
			}
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if errors.Is(err, context.Canceled) {
				return
			}
			rs.writeOffline(w, r)
		},
	}
	hs := &relayHubSession{
		sess:    sess,
		tr:      tr,
		proxy:   rp,
		hubName: hubName,
		since:   time.Now(),
		remote:  r.RemoteAddr,
	}
	rs.swapSession(hs)
	log.Printf("relay: hub %q connected from %s", hubName, r.RemoteAddr)
	<-sess.CloseChan()
	tr.CloseIdleConnections()
	rs.clearSession(hs)
	log.Printf("relay: hub %q disconnected", hubName)
}

func (rs *RelayServer) handleForward(w http.ResponseWriter, r *http.Request) {
	cur := rs.currentSession()
	if cur == nil || cur.proxy == nil {
		rs.writeOffline(w, r)
		return
	}
	cur.proxy.ServeHTTP(w, r)
}

func (rs *RelayServer) writeOffline(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	accept := r.Header.Get("Accept")
	if strings.HasPrefix(r.URL.Path, "/api/") || strings.Contains(accept, "application/json") || strings.Contains(accept, "text/event-stream") {
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{
			"error":         "本地主力电脑当前离线或休眠中，唤醒后将自动恢复连接",
			"relay_offline": true,
		})
		return
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.WriteHeader(http.StatusServiceUnavailable)
	_, _ = io.WriteString(w, `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta http-equiv="refresh" content="5"><title>Collie Relay · 等待本地电脑上线</title><style>body{font-family:-apple-system,system-ui,sans-serif;background:#0f1115;color:#e5e7eb;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:24px;box-sizing:border-box}.card{max-width:420px;background:#181b22;border:1px solid #2a2f3a;border-radius:16px;padding:24px;text-align:center}h2{margin:0 0 8px;font-size:18px}p{margin:0;color:#9ca3af;font-size:14px;line-height:1.6}</style></head><body><div class="card"><h2>本地主力电脑当前离线</h2><p>跳板机转发服务运行正常，正在等待本地 Collie Hub 建立反向隧道（每 5 秒自动刷新）。</p></div></body></html>`)
}

// Connect to the old server implementation on a random loopback port.
// Both direct and tunneled tests use the identical Hub handler.
func mobileJumpbox(t *testing.T, s *Server, h http.Handler) string {
	t.Helper()
	secret := randomToken()
	relay := NewRelayServer(secret, "")
	jump := httptest.NewServer(relay.Handler())
	m, err := parseMobileRelay(jump.URL, secret)
	must(t, err)
	s.mobileRelay = m
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error, 1)
	go func() { done <- m.serve(ctx, secret, h) }()
	t.Cleanup(func() {
		cancel()
		relay.Close()
		jump.Close()
		select {
		case <-done:
		case <-time.After(4 * time.Second):
			t.Error("tunnel did not stop")
		}
	})
	deadline := time.Now().Add(6 * time.Second)
	for !m.connected.Load() || relay.currentSession() == nil {
		if time.Now().After(deadline) {
			t.Fatal("relay did not connect")
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Log("connected to legacy loopback jumpbox")
	return jump.URL
}

func TestMobileRelay(t *testing.T) {
	for _, raw := range []string{"http://example.org", "https://user@example.org", "https://example.org/?credential=bad", "file:///local"} {
		if _, err := parseMobileRelay(raw, "test"); err == nil {
			t.Fatal("unsafe relay accepted")
		}
	}
	s := &Server{token: randomToken()}
	h := s.auth(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if !s.relayStatus().Connected {
			t.Error("missing relay state")
		}
		writeJSON(w, 200, s.relayStatus())
	}))
	base := mobileJumpbox(t, s, h)
	for _, auth := range []bool{false, true} {
		req, err := http.NewRequestWithContext(t.Context(), "GET", base+"/api/mobile/bootstrap", nil)
		must(t, err)
		expected := 401
		if auth {
			req.Header.Set("Authorization", "Bearer "+s.token)
			expected = 200
		}
		resp, err := (&http.Client{Timeout: 4 * time.Second}).Do(req)
		must(t, err)
		resp.Body.Close()
		if resp.StatusCode != expected {
			t.Fatalf("relay status %d want %d", resp.StatusCode, expected)
		}
	}
}
