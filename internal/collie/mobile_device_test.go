package collie

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// Used only by the dedicated emulator run. Real HTTP, auth, SQLite and
// snapshots. A deterministic reply takes the place of an external LLM.
func TestMobileDeviceHub(t *testing.T) {
	ready := os.Getenv("PLUS_DEVICE_READY")
	if ready == "" {
		t.Skip("requires isolated emulator")
	}
	home := t.TempDir()
	t.Setenv("COLLIE_HOME", home)
	s := &Server{home: home, herdr: newHerdr(filepath.Join(home, "missing.sock"), "fixture", home), token: randomToken()}
	sp, err := newSuper(s, home)
	must(t, err)
	defer sp.db.Close()
	defer sp.stopSearchBackfill()
	s.sup = sp
	s.auths = newAuth(sp.db, s.token)
	routes := s.Routes()
	seed, _ := sp.Reply(mainThread, "Plus ready", "", nil)
	if seed == nil {
		t.Fatal("seed")
	}
	var streams, posts, delta, images atomic.Int32
	var last struct{ Entry, Trigger, Text string }
	var mu sync.Mutex
	var cutOnce, doneOnce sync.Once
	cut := make(chan struct{})
	done := make(chan struct{})
	handler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		t.Logf("%s %s", r.Method, r.URL.Path)
		switch r.URL.Path {
		case "/fixture/pair":
			code, _ := s.auths.newCode("browser")
			fmt.Fprint(w, code)
			return
		case "/fixture/cut":
			cutOnce.Do(func() { close(cut) })
			return
		case "/fixture/done":
			doneOnce.Do(func() { close(done) })
			return
		case "/api/events":
			if !s.authed(r) {
				w.WriteHeader(401)
				return
			}
			n := streams.Add(1)
			t.Logf("authenticated SSE connection %d", n)
			if n == 1 {
				ctx, cancel := context.WithCancel(r.Context())
				defer cancel()
				go func() {
					select {
					case <-cut:
						cancel()
					case <-ctx.Done():
					}
				}()
				routes.ServeHTTP(w, r.WithContext(ctx))
				select {
				case <-cut:
					sp.Reply(mainThread, "Offline receipt", "", nil)
				default:
				}
				return
			}
		case "/api/super/say":
			if !s.authed(r) {
				w.WriteHeader(401)
				return
			}
			rr := httptest.NewRecorder()
			r.Header.Del("Accept-Encoding")
			routes.ServeHTTP(rr, r)
			var ack struct{ Entry, Trigger, Text string }
			if rr.Code != 200 || json.Unmarshal(rr.Body.Bytes(), &ack) != nil || ack.Entry == "" || ack.Trigger == "" {
				t.Logf("unexpected say status %d", rr.Code)
				w.WriteHeader(500)
				return
			}
			n := posts.Add(1)
			t.Logf("persisted user message %d -> %s / %s", n, ack.Entry, ack.Trigger)
			mu.Lock()
			last = ack
			mu.Unlock()
			w.Header().Set("Content-Type", "application/json")
			w.Write(rr.Body.Bytes())
			return
		case "/fixture/start", "/fixture/fail", "/fixture/reply":
			mu.Lock()
			ack := last
			mu.Unlock()
			if r.URL.Path == "/fixture/reply" {
				sp.Reply(mainThread, "Hub "+ack.Text, ack.Entry, nil)
				return
			}
			sp.mu.Lock()
			defer sp.mu.Unlock()
			tr := sp.st.trigger(ack.Trigger)
			if tr == nil || tr.Receipt == nil {
				w.WriteHeader(409)
				return
			}
			tr.Status, tr.Receipt.State = "queued", "sending"
			if r.URL.Path == "/fixture/fail" {
				tr.Status, tr.Receipt.State = "failed", "failed"
				tr.Receipt.Reason = "测试会话已停止"
			}
			sp.notifySubscribersLocked()
			return
		case "/api/uploads":
			rr := httptest.NewRecorder()
			r.Header.Del("Accept-Encoding")
			routes.ServeHTTP(rr, r)
			var image struct{ Path string }
			if rr.Code != 200 || json.Unmarshal(rr.Body.Bytes(), &image) != nil || image.Path == "" {
				w.WriteHeader(500)
				return
			}
			_, _, err := sp.reply(mainThread, "Preview", "", nil, false, nil,
				[]replyFile{{Name: "sample.png", Path: image.Path}}, "", "", "")
			if err != nil {
				w.WriteHeader(500)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			w.Write(rr.Body.Bytes())
			return
		case "/api/file":
			if s.authed(r) && r.URL.Query().Get("as") == "image" {
				images.Add(1)
			}
		case "/api/mobile/sync":
			if s.authed(r) {
				delta.Add(1)
			}
		case "/api/history":
			writeJSON(w, 200, map[string]any{"sessions": []map[string]string{{"id": "demo", "title": "Sample history", "kind": "codex", "session": "example"}}})
			return
		case "/api/transcript":
			writeJSON(w, 200, map[string]any{"messages": []map[string]string{{"kind": "assistant", "text": "Sample transcript"}}})
			return
		case "/api/external":
			writeJSON(w, 200, map[string]any{"sessions": []string{}})
			return
		case "/api/pair", "/api/mobile/bootstrap", "/api/super/seen", "/api/chat/read", "/api/mobile/threads":
		default:
			w.WriteHeader(404)
			return
		}
		routes.ServeHTTP(w, r)
	})
	var base string
	if os.Getenv("PLUS_DEVICE_RELAY") == "1" {
		base = mobileJumpbox(t, s, handler)
	} else {
		ts := httptest.NewServer(handler)
		defer ts.Close()
		defer ts.CloseClientConnections()
		base = ts.URL
	}
	must(t, os.WriteFile(ready, []byte(strings.TrimPrefix(base, "http://127.0.0.1:")), 0600))
	select {
	case <-done:
	case <-time.After(240 * time.Second):
		t.Fatal("device timeout")
	}
	t.Logf("authenticated images=%d", images.Load())
	t.Logf("authenticated streams=%d sends=%d sync=%d", streams.Load(), posts.Load(), delta.Load())
	if streams.Load() < 2 || posts.Load() != 3 || images.Load() < 1 || delta.Load() < 2 {
		t.Error("missing round trip or reconnect")
	}
}
