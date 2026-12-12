package collie

import (
	"bytes"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"testing"
	"time"
)

func TestMobilePlusContract(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("COLLIE_HOME", dir)
	s := &Server{home: dir, token: randomToken(), herdr: newHerdr(filepath.Join(dir, "missing.sock"), "fixture", dir)}
	sp, err := newSuper(s, dir)
	must(t, err)
	defer sp.db.Close()
	defer sp.stopSearchBackfill()
	s.sup = sp
	s.auths = newAuth(sp.db, s.token)
	code, _ := s.auths.newCode("browser")
	_, token, err := s.auths.redeem(code, "browser", "mock", "Android")
	must(t, err)
	s.auths.save()
	s.auths = newAuth(sp.db, s.token) // same stored pairing, no re-pair
	h := s.Routes()
	req := func(method, path string, body []byte, auth string, status int) []byte {
		r := httptest.NewRequest(method, path, bytes.NewReader(body))
		r.Header.Set("User-Agent", "okhttp/4.12.0")
		if auth != "" {
			r.Header.Set("Authorization", "Bearer "+auth)
		}
		w := httptest.NewRecorder()
		h.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s: got %d want %d", r.URL.Path, w.Code, status)
		}
		return w.Body.Bytes()
	}
	for _, p := range []string{"/api/mobile/bootstrap", "/api/mobile/sync", "/api/events", "/api/file?as=image", "/api/super/earlier?before=e2"} {
		req("GET", p, nil, "", 401)
	}
	for _, p := range []string{"/api/super/say", "/api/chat/read", "/api/chat/clap", "/api/uploads", "/api/super/dismiss"} {
		req("POST", p, nil, "invalid", 401)
	}
	data := []byte{137, 80, 78, 71, 13, 10, 26, 10, 0, 1, 2}
	var file struct{ Path string }
	must(t, json.Unmarshal(req("POST", "/api/uploads?name=fixture.png", data, token, 200), &file))
	if file.Path == "" || !bytes.Equal(req("GET", "/api/file?as=image&path="+url.QueryEscape(file.Path), nil, token, 200), data) {
		t.Fatal("image mismatch")
	}
	e, _, err := sp.reply(mainThread, "fixture", "", []string{"OK", "No"}, false, nil, []replyFile{{Name: "fixture.png", Path: file.Path}}, "", "", "")
	must(t, err)
	var boot struct {
		Super struct {
			Entries []struct{ Files []string }
			Pending []PendingItem
		}
	}
	must(t, json.Unmarshal(req("GET", "/api/mobile/bootstrap", nil, token, 200), &boot))
	if len(boot.Super.Entries) != 1 || len(boot.Super.Entries[0].Files) != 1 || boot.Super.Entries[0].Files[0] != file.Path || len(boot.Super.Pending) != 1 {
		t.Fatal("bad mobile files/pending")
	}
	text := []byte(fmt.Sprintf(`{"text":"custom choice","re":%q,"client_msg_id":"and_fixture"}`, e.ID))
	a := req("POST", "/api/super/say", text, token, 200)
	if !bytes.Equal(a, req("POST", "/api/super/say", text, token, 200)) {
		t.Fatal("retry was not idempotent")
	}
	req("POST", "/api/chat/read", []byte(fmt.Sprintf(`{"entry_id":%q}`, e.ID)), token, 200)
	req("POST", "/api/chat/clap", []byte(fmt.Sprintf(`{"entry_id":%q,"delta":1}`, e.ID)), token, 200)
	var sync struct {
		Entries []struct {
			Client string `json:"client_msg_id"`
		}
		Claps   map[string]int
		Picks   map[string]DecisionPick `json:"resolved_picks"`
		Pending []PendingItem
	}
	must(t, json.Unmarshal(req("GET", "/api/mobile/sync?after_n=1", nil, token, 200), &sync))
	if len(sync.Entries) != 1 || sync.Entries[0].Client != "and_fixture" || sync.Claps[e.ID] != 1 || sync.Picks[e.ID].State != "custom" || len(sync.Pending) != 0 {
		t.Fatal("mutable state or dedup mismatch")
	}
	check, _ := sp.Reply(mainThread, "dismiss me", "", nil, true)
	req("POST", "/api/super/dismiss", []byte(fmt.Sprintf(`{"id":%q}`, check.ID)), token, 200)
	var earlier struct {
		Entries []struct {
			Files []string
			Pick  *DecisionPick
		}
	}
	must(t, json.Unmarshal(req("GET", "/api/super/earlier?before=e999", nil, token, 200), &earlier))
	if len(earlier.Entries) != 3 || len(earlier.Entries[0].Files) != 1 || earlier.Entries[2].Pick == nil || earlier.Entries[2].Pick.State != "dismissed" {
		t.Fatal("history lost image or dismissal")
	}
	// A mobile frame and a companion summary cannot share a wire format.
	r := httptest.NewRequest(http.MethodGet, "/api/events?workers=summary&entries=0", nil)
	r.Header.Set("Authorization", "Bearer "+token)
	r.Header.Set("User-Agent", "okhttp/4.12.0")
	if mobileChatRequest(r) {
		t.Fatal("companion was misclassified")
	}
	sp.flush()
	tx, err := sp.db.Begin()
	must(t, err)
	for n := 100; n <= 1200; n++ {
		must(t, writeEntry(tx, &Entry{ID: fmt.Sprintf("e%d", n), Thread: mainThread, Role: "collie", At: time.Now(), Text: "history"}))
	}
	must(t, tx.Commit())
	var gap struct{ Entries []*Entry }
	must(t, json.Unmarshal(req("GET", "/api/mobile/sync?after_n=99", nil, token, 200), &gap))
	if len(gap.Entries) != 1101 || gap.Entries[0].ID != "e100" || gap.Entries[1100].ID != "e1200" {
		t.Fatal("lost reconnect gap")
	}
}
