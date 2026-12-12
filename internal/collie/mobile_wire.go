package collie

import (
	"encoding/json"
	"net/http"
	"slices"
	"strings"
	"time"
)

// Chat 1.1.x uses bare OkHttp requests. Keep the upstream companion's
// entries=0, browser, and worker-summary contracts untouched. This only
// selects a response shape, after normal Hub authorization.
func mobileChatRequest(r *http.Request) bool {
	q := r.URL.Query()
	return q.Get("entries") != "0" && q.Get("workers") == "" &&
		strings.HasPrefix(r.Header.Get("Authorization"), "Bearer ") &&
		(strings.HasPrefix(r.UserAgent(), "okhttp/") || r.Header.Get("X-Collie-Client") == "android-chat")
}

type DecisionPick struct {
	State string    `json:"state"`
	Text  string    `json:"text,omitempty"`
	At    time.Time `json:"at,omitzero"`
}
type mobileEntry struct {
	*Entry
	Files       []string      `json:"files,omitempty"`
	ClientMsgID string        `json:"client_msg_id,omitempty"`
	Pick        *DecisionPick `json:"pick,omitempty"`
	Claps       int           `json:"claps,omitempty"`
}
type mobileSuper struct {
	Relay *relayView `json:"relay,omitempty"`
	superView
	Entries  []mobileEntry `json:"entries"`
	LastRead string        `json:"last_read_entry_id"`
}

func (sp *Super) mobilePickLocked(e *Entry) *DecisionPick {
	if !isDecision(e) {
		return nil
	}
	d := sp.decisionLocked(e.ID)
	if d == nil || d.Status == decisionOpen {
		return nil
	}
	if d.Answer == nil || d.Answer.Dismissed {
		return &DecisionPick{State: "dismissed"}
	}
	state := "picked"
	if !slices.Contains(e.Options, d.Answer.Choice) {
		state = "custom"
	}
	return &DecisionPick{State: state, Text: d.Answer.Choice, At: d.Answer.At}
}

// Read only visible rows. Remote machines cannot be addressed by the
// old path-only attachment contract, so never resolve those paths locally.
func (sp *Super) mobileEntriesLocked(es []*Entry, claps map[string]int) []mobileEntry {
	out := make([]mobileEntry, 0, len(es))
	for _, e := range es {
		if e == nil || e.SilentPick || e.Removed || e.quietAsk() {
			continue
		}
		m := mobileEntry{Entry: e, ClientMsgID: e.ClientID, Pick: sp.mobilePickLocked(e), Claps: claps[e.ID]}
		for _, f := range e.Files {
			if f.Machine == "" {
				m.Files = append(m.Files, f.Path)
			}
		}
		out = append(out, m)
	}
	return out
}
func (sp *Super) mobileEntries(es []*Entry) []mobileEntry {
	sp.mu.Lock()
	defer sp.mu.Unlock()
	return sp.mobileEntriesLocked(es, sp.mobileClapsLocked())
}
func (sp *Super) mobileView(v superView) mobileSuper {
	return mobileSuper{sp.s.relayStatus(), v, sp.mobileEntries(v.Entries), v.Read.ID}
}

const mobileClapsKey = "plus_chat_claps"

func (sp *Super) mobileClapsLocked() map[string]int {
	m := map[string]int{}
	if sp.db != nil {
		var raw string
		if sp.db.QueryRow("SELECT v FROM kv WHERE k=?", mobileClapsKey).Scan(&raw) == nil {
			_ = json.Unmarshal([]byte(raw), &m)
		}
	}
	return m
}
func (s *Server) mobileClap(w http.ResponseWriter, r *http.Request) {
	var b struct {
		ID    string `json:"entry_id"`
		Delta int    `json:"delta"`
	}
	if !decode(w, r, &b) {
		return
	}
	sp := s.sup
	sp.mu.Lock()
	defer sp.mu.Unlock()
	e, _ := sp.entryLocked(b.ID)
	if e == nil || !isMainChatMessage(e) || e.Role != "collie" {
		writeJSON(w, 400, map[string]string{"error": "invalid entry"})
		return
	}
	m := sp.mobileClapsLocked()
	m[e.ID] = min(50, max(0, m[e.ID]+min(50, max(-50, b.Delta))))
	raw, _ := json.Marshal(m)
	if _, err := sp.db.Exec("INSERT INTO kv(k,v) VALUES(?,?) ON CONFLICT(k) DO UPDATE SET v=excluded.v", mobileClapsKey, string(raw)); err != nil {
		fail(w, err)
		return
	}
	sp.notifySubscribersLocked()
	writeJSON(w, 200, map[string]any{"ok": true, "claps": m[e.ID]})
}
