package collie

import (
	"bytes"
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

func TestMobileRelayPublicPrefix(t *testing.T) {
	const base = "https://relay.example.org/tenant/mobile"
	m, err := parseMobileRelay(base, randomToken())
	must(t, err)
	s := &Server{mobileRelay: m}
	if s.phonePairingAddress() != base || s.pairingHTTPSAddress() != "" {
		t.Fatal("lost public path or changed APNS origin")
	}
	r := httptest.NewRequest("POST", "http://other.invalid/api/pair/new", nil)
	if got := s.addresses(r); len(got) == 0 || got[0] != base {
		t.Fatal("relay prefix missing or shadowed by request host")
	}
	if got := s.addresses(nil); len(got) == 0 || pairURL(got[0], "EXAMPLE1") != base+"/?pair=EXAMPLE1" {
		t.Fatal("pair link lost prefix")
	}
	s.publicURLs = []string{"https://phone.example.org/preferred", base}
	if s.phonePairingAddress() != s.publicURLs[0] {
		t.Fatal("manual phone URL priority lost")
	}
	got := s.addresses(r)
	if got[0] != s.publicURLs[0] || got[1] != base || strings.Count(strings.Join(got, ","), base) != 1 {
		t.Fatal("explicit address not first or duplicated")
	}
}

func TestMobileRelaySettingsSurviveWrites(t *testing.T) {
	home := t.TempDir()
	db, err := openDB(filepath.Join(home, "herd.db"))
	must(t, err)
	defer db.Close()
	const raw = `{"relay_enabled":true,"relay_url":"https://relay.example.org/a/b","relay_insecure_tls":false}`
	_, err = db.Exec("INSERT INTO kv(k,v) VALUES('settings',?)", raw)
	must(t, err)
	st, err := loadState(db)
	must(t, err)
	verify := func() {
		t.Helper()
		var b []byte
		must(t, db.QueryRow("SELECT v FROM kv WHERE k='settings'").Scan(&b))
		var fields map[string]any
		must(t, json.Unmarshal(b, &fields))
		if fields["relay_enabled"] != true || fields["relay_insecure_tls"] != false || fields["relay_url"] != "https://relay.example.org/a/b" {
			t.Fatal("settings write lost a legacy field")
		}
	}
	must(t, saveState(db, st, nil))
	verify()
	tx, err := db.Begin()
	must(t, err)
	defer tx.Rollback()
	must(t, (&autoPickChanges{Settings: &st.Settings}).writeTx(tx))
	must(t, tx.Commit())
	verify()
}

type fakeRelayStore struct {
	key   string
	reads int
}

func (f *fakeRelayStore) GetKey(kind, key string) string {
	f.reads++
	if kind != "relay" || key != "secret" {
		return ""
	}
	return f.key
}

func TestMobileRelayConfiguration(t *testing.T) {
	dir := t.TempDir()
	db, err := openDB(filepath.Join(dir, "herd.db"))
	must(t, err)
	defer db.Close()
	const old = "https://old.example.org/one/two"
	const next = "https://new.example.org/team"
	saved, chosen := randomToken(), randomToken()
	set := func(enabled bool, raw string, skip bool) {
		t.Helper()
		b, err := json.Marshal(map[string]any{"relay_enabled": enabled, "relay_url": raw, "relay_insecure_tls": skip})
		must(t, err)
		_, err = db.Exec("INSERT OR REPLACE INTO kv(k,v) VALUES('settings',?)", string(b))
		must(t, err)
	}
	store := &fakeRelayStore{key: saved}
	open := func(path string) (relaySecretStore, error) {
		if path != dir {
			t.Fatal("escaped data directory")
		}
		return store, nil
	}
	check := func(over relayOverride, wantBase, wantKey string, wantErr bool, reads int) {
		t.Helper()
		store.reads = 0
		m, key, err := resolveMobileRelay(db, dir, over, open)
		if (err != nil) != wantErr || store.reads != reads || key != wantKey || (m == nil) != (wantBase == "") {
			t.Fatal("wrong configuration source or outcome")
		}
		if m != nil && m.publicBase() != wantBase {
			t.Fatal("wrong endpoint")
		}
		if err != nil && (strings.Contains(err.Error(), saved) || strings.Contains(err.Error(), chosen)) {
			t.Fatal("credential in error")
		}
	}
	empty := relayOverride{}
	check(empty, "", "", false, 0)
	set(false, old, true)
	check(empty, "", "", false, 0)
	set(true, old+"/", false)
	check(empty, old, saved, false, 1)
	check(relayOverride{explicit: true, url: next, secret: chosen}, next, chosen, false, 0)
	check(relayOverride{explicit: true}, "", "", false, 0)
	check(relayOverride{explicit: true, url: next}, "", "", true, 0)
	check(relayOverride{explicit: true, secret: chosen}, "", "", true, 0)
	check(empty, old, saved, false, 1)
	set(true, old, true)
	check(empty, "", "", true, 0)
	set(true, old, false)
	store.key = ""
	check(empty, "", "", true, 1)
	store.key = saved
	for _, invalid := range []string{"", "http://public.example.org", "ftp://relay.example.org", "https://name@example.org", "https://example.org/a/../b", old + "?", old + "#x", old + "?secret=" + saved} {
		set(true, invalid, false)
		check(empty, "", "", true, 1)
	}
	set(true, old, false)
	_, _, err = resolveMobileRelay(db, dir, empty, func(string) (relaySecretStore, error) { return nil, errors.New(saved) })
	if err != errRelayStore {
		t.Fatal("private error escaped")
	}
}

func TestMobileRelayPrivateFile(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "secrets.json")
	key := randomToken()
	b, _ := json.Marshal(map[string]any{"relay": map[string]string{"secret": key}, "other": map[string]string{"secret": randomToken()}})
	expectRefused := func() {
		t.Helper()
		if _, err := openRelaySecrets(dir); err != errRelayStore {
			t.Fatal("expected private store error")
		}
	}
	expectRefused()
	must(t, os.WriteFile(path, b, 0600))
	store, err := openRelaySecrets(dir)
	must(t, err)
	if store.GetKey("relay", "secret") != key || store.GetKey("other", "secret") != "" {
		t.Fatal("wrong private slot")
	}
	after, err := os.ReadFile(path)
	must(t, err)
	if !bytes.Equal(b, after) {
		t.Fatal("store was rewritten")
	}
	if runtime.GOOS != "windows" {
		must(t, os.Chmod(path, 0644))
		expectRefused()
		info, err := os.Stat(path)
		must(t, err)
		if info.Mode().Perm() != 0644 {
			t.Fatal("source permissions changed")
		}
		must(t, os.Chmod(path, 0600))
	}
	must(t, os.WriteFile(path, []byte("{"), 0600))
	expectRefused()
	if runtime.GOOS != "windows" {
		must(t, os.Remove(path))
		target := filepath.Join(t.TempDir(), "redirect")
		must(t, os.WriteFile(target, b, 0600))
		must(t, os.Symlink(target, path))
		expectRefused()
	}
}

func TestMobileRelayLegacyPrefixedPairAndSync(t *testing.T) {
	dir := t.TempDir()
	t.Setenv("COLLIE_HOME", dir)
	t.Setenv("HOME", dir)
	s := &Server{token: randomToken(), home: dir, herdr: newHerdr(filepath.Join(dir, "absent.sock"), "probe", dir)}
	sp, err := newSuper(s, dir)
	must(t, err)
	defer sp.db.Close()
	defer sp.stopSearchBackfill()
	s.setSuper(sp)
	s.auths = newAuth(sp.db, s.token)
	secret := randomToken()
	box := NewRelayServer(secret, "")
	prefix := "/team/hub"
	jump := httptest.NewServer(http.StripPrefix(prefix, box.Handler()))
	defer jump.Close()
	defer box.Close()
	base := jump.URL + prefix
	raw, _ := json.Marshal(map[string]any{"relay_enabled": true, "relay_url": base + "/"})
	_, err = sp.db.Exec("INSERT OR REPLACE INTO kv(k,v) VALUES('settings',?)", string(raw))
	must(t, err)
	store := &fakeRelayStore{key: secret}
	relay, key, err := resolveMobileRelay(sp.db, dir, relayOverride{}, func(string) (relaySecretStore, error) { return store, nil })
	must(t, err)
	s.mobileRelay = relay
	ctx, cancel := context.WithCancel(t.Context())
	done := make(chan error, 1)
	go func() { done <- relay.serve(ctx, key, s.Routes()) }()
	defer func() {
		cancel()
		select {
		case <-done:
		case <-time.After(5 * time.Second):
			t.Error("tunnel did not exit")
		}
	}()
	until := time.Now().Add(6 * time.Second)
	for !relay.connected.Load() || box.currentSession() == nil {
		if time.Now().After(until) {
			t.Fatal("loopback prefix upgrade failed")
		}
		time.Sleep(10 * time.Millisecond)
	}
	request := func(method, path, token string, payload any, out any) {
		t.Helper()
		body, err := json.Marshal(payload)
		must(t, err)
		req, err := http.NewRequestWithContext(ctx, method, base+path, bytes.NewReader(body))
		must(t, err)
		req.Header.Set("User-Agent", "okhttp/4.12.0")
		req.Header.Set("Content-Type", "application/json")
		if token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
		resp, err := (&http.Client{Timeout: 8 * time.Second}).Do(req)
		must(t, err)
		defer resp.Body.Close()
		if resp.StatusCode != 200 {
			t.Fatalf("HTTP %d", resp.StatusCode)
		}
		data, err := io.ReadAll(resp.Body)
		must(t, err)
		if bytes.Contains(data, []byte(secret)) {
			t.Fatal("private relay value in HTTP response")
		}
		must(t, json.Unmarshal(data, out))
	}
	var pair struct {
		Code      string
		Addresses []string
	}
	request("POST", "/api/pair/new", s.token, map[string]string{"kind": "browser"}, &pair)
	if len(pair.Addresses) == 0 || pair.Addresses[0] != base || pair.Code == "" {
		t.Fatal("bad published pairing address")
	}
	var device struct{ Token string }
	request("POST", "/api/pair", "", map[string]any{"kind": "browser", "code": pair.Code, "name": "isolated", "want_token": true}, &device)
	if device.Token == "" {
		t.Fatal("no device credential")
	}
	var boot struct {
		Addresses []string
		Relay     relayView
	}
	request("GET", "/api/mobile/bootstrap", device.Token, nil, &boot)
	if len(boot.Addresses) == 0 || boot.Addresses[0] != base || !boot.Relay.Connected || boot.Relay.URL != base {
		t.Fatal("bad bootstrap")
	}
	var ack struct{ Entry string }
	request("POST", "/api/super/say", device.Token, map[string]string{"text": "prefix round trip", "client_msg_id": "android_fixture"}, &ack)
	if ack.Entry == "" {
		t.Fatal("no entry")
	}
	sp.Reply(mainThread, "answered", ack.Entry, nil)
	var delta struct {
		Entries []struct {
			Text   string
			Client string `json:"client_msg_id"`
		}
	}
	request("GET", "/api/mobile/sync?after_n=0", device.Token, nil, &delta)
	if len(delta.Entries) != 2 || delta.Entries[0].Client != "android_fixture" || delta.Entries[1].Text != "answered" {
		t.Fatal("legacy round trip failed")
	}
}

func TestMobileRelayRejectUntrustedTLS(t *testing.T) {
	var reached atomic.Bool
	jump := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { reached.Store(true) }))
	defer jump.Close()
	secret := randomToken()
	m, err := parseMobileRelay(jump.URL+"/private/prefix", secret)
	must(t, err)
	ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
	defer cancel()
	err = m.serve(ctx, secret, http.NotFoundHandler())
	var certErr *tls.CertificateVerificationError
	if !errors.As(err, &certErr) || reached.Load() || m.connected.Load() {
		t.Fatal("relay must verify certificate before sending authentication")
	}
}
