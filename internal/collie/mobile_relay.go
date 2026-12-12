package collie

import (
	"bufio"
	"context"
	"crypto/tls"
	"errors"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"strings"
	"sync/atomic"
	"time"

	"github.com/hashicorp/yamux"
)

// Opt-in outbound connection to an existing Collie jumpbox. The relay
// authenticates the tunnel; every proxied request still needs Hub auth.
const relayUpgradeHeader = "collie-relay"

type mobileRelay struct {
	base      *url.URL
	connected atomic.Bool
}

func (m *mobileRelay) publicBase() string { return strings.TrimRight(m.base.String(), "/") }

type relayView struct {
	Enabled   bool   `json:"enabled"`
	URL       string `json:"url"`
	HasSecret bool   `json:"has_secret"`
	Connected bool   `json:"connected"`
}

func (s *Server) relayStatus() *relayView {
	if s.mobileRelay == nil {
		return nil
	}
	return &relayView{true, s.mobileRelay.publicBase(), true, s.mobileRelay.connected.Load()}
}

func parseMobileRelay(raw, secret string) (*mobileRelay, error) {
	if raw == "" && secret == "" {
		return nil, nil
	}
	u, err := url.Parse(raw)
	if err != nil || u.Hostname() == "" || u.User != nil || u.RawQuery != "" || u.ForceQuery || u.Fragment != "" || strings.Contains(raw, "#") ||
		(u.Scheme != "https" && !(u.Scheme == "http" && net.ParseIP(u.Hostname()).IsLoopback())) ||
		strings.TrimSpace(secret) == "" || strings.ContainsAny(secret, "\r\n") {
		return nil, errors.New("set both COLLIE_RELAY_URL (HTTPS, or loopback HTTP) and COLLIE_RELAY_SECRET")
	}
	// Keep the escaped prefix opaque. In particular URL.JoinPath would
	// silently fold interior slashes and dot segments.
	for _, segment := range strings.Split(u.Path, "/") {
		if segment == "." || segment == ".." {
			return nil, errors.New("invalid relay path prefix")
		}
	}
	return &mobileRelay{base: u}, nil
}

func (m *mobileRelay) run(ctx context.Context, secret string, h http.Handler) {
	for ctx.Err() == nil {
		err := m.serve(ctx, secret, h)
		if ctx.Err() != nil {
			return
		}
		if errors.Is(err, errRelayDenied) {
			log.Print("mobile relay: authentication rejected, check configuration")
			return
		}
		log.Print("mobile relay: disconnected, retrying")
		select {
		case <-ctx.Done():
			return
		case <-time.After(5 * time.Second):
		}
	}
}

var errRelayDenied = errors.New("relay authentication failed")

func (m *mobileRelay) serve(ctx context.Context, secret string, h http.Handler) error {
	u := m.base
	port := u.Port()
	if port == "" {
		port = "443"
		if u.Scheme == "http" {
			port = "80"
		}
	}
	addr := net.JoinHostPort(u.Hostname(), port)
	d := net.Dialer{Timeout: 10 * time.Second}
	conn, err := d.DialContext(ctx, "tcp", addr)
	if err != nil {
		return err
	}
	defer conn.Close()
	stop := context.AfterFunc(ctx, func() { conn.Close() })
	defer stop()
	conn.SetDeadline(time.Now().Add(15 * time.Second))
	var wire net.Conn = conn
	if u.Scheme == "https" {
		wire = tls.Client(conn, &tls.Config{ServerName: u.Hostname(), NextProtos: []string{"http/1.1"}, MinVersion: tls.VersionTLS12})
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, m.publicBase()+"/_relay/connect", nil)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+secret)
	req.Header.Set("Connection", "Upgrade")
	req.Header.Set("Upgrade", relayUpgradeHeader)
	req.Header.Set("X-Collie-Version", version)
	if err = req.Write(wire); err != nil {
		return err
	}
	br := bufio.NewReader(wire)
	resp, err := http.ReadResponse(br, req)
	if err != nil {
		return err
	}
	if resp.StatusCode == 401 || resp.StatusCode == 403 {
		return errRelayDenied
	}
	if resp.StatusCode != 101 || !strings.EqualFold(resp.Header.Get("Upgrade"), relayUpgradeHeader) {
		return errors.New("invalid relay upgrade")
	}
	conn.SetDeadline(time.Time{})
	cfg := yamux.DefaultConfig()
	cfg.LogOutput = io.Discard
	cfg.KeepAliveInterval = 15 * time.Second
	cfg.ConnectionWriteTimeout = 10 * time.Second
	session, err := yamux.Server(&bufConn{Conn: wire, r: br}, cfg)
	if err != nil {
		return err
	}
	defer session.Close()
	srv := &http.Server{Handler: h, ReadHeaderTimeout: 10 * time.Second}
	defer srv.Close()
	m.connected.Store(true)
	defer m.connected.Store(false)
	return srv.Serve(session)
}
