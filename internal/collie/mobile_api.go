package collie

import (
	"context"
	"net/http"
	"slices"
	"sort"
	"strconv"
	"strings"
	"time"
)

// Mobile-first REST & delta sync endpoints for the native Android client.
// Designed for instant cold start over Room + low-bandwidth incremental catch-up
// over cellular / jumpbox relay networks, plus one-shot terminal & approval snapshots.

type MobileThreadItem struct {
	ID            string    `json:"id"`
	Title         string    `json:"title"`
	LastAt        time.Time `json:"last_at"`
	Subscribers   []string  `json:"subscribers"`
	ActiveWorkers []string  `json:"active_workers"`
	Preview       string    `json:"preview,omitempty"`
}

func (s *Server) mobileRoutes(mux *http.ServeMux) {
	api := func(pattern string, h http.HandlerFunc) { mux.Handle(pattern, s.auth(h)) }
	api("POST /api/chat/read", s.superRead)
	api("POST /api/chat/clap", s.mobileClap)
	api("GET /api/mobile/bootstrap", s.mobileBootstrap)
	api("GET /api/mobile/sync", s.mobileSync)
	api("GET /api/mobile/threads", s.mobileThreads)
	api("GET /api/mobile/thread", s.mobileThreadDetail)
}

func (s *Server) mobileExternalSnapshot(w http.ResponseWriter, r *http.Request) {
	e := s.viewableByID(r.PathValue("id"))
	if e == nil || e.path == "" {
		writeJSON(w, 404, map[string]string{"error": "没有找到这个会话的记录"})
		return
	}
	tr := newTranscript(e.path, e.format)
	if err := tr.load(r.Context(), nil, true); err != nil {
		fail(w, err)
		return
	}
	var sync msgSync
	writeJSON(w, 200, sync.patch(tr))
}

func (s *Server) maxEntrySeqLocked() int64 {
	var maxN int64
	for _, e := range s.sup.st.Entries {
		if n := idNum(e.ID); n > maxN {
			maxN = n
		}
	}
	return maxN
}

func (s *Server) buildMobileThreadsLocked() []MobileThreadItem {
	sp := s.sup
	latestByThread := map[string]*Entry{}
	for _, e := range sp.st.Entries {
		if e.SilentPick || e.Removed || e.quietAsk() {
			continue
		}
		th := e.Thread
		if th == "" {
			th = mainThread
		}
		if e.Role == "user" || e.Role == "collie" || (e.Role == "event" && !e.quietAsk()) {
			latestByThread[th] = e
		}
	}

	activeByThread := map[string][]string{}
	for _, w := range sp.st.Workers {
		if w != nil && !w.Ended {
			th := w.Thread
			if th == "" {
				th = mainThread
			}
			activeByThread[th] = append(activeByThread[th], w.Name)
		}
	}
	for th := range activeByThread {
		sort.Strings(activeByThread[th])
	}

	seen := map[string]bool{mainThread: true}
	var out []MobileThreadItem

	mainLast := time.Now()
	mainPreview := ""
	if e := latestByThread[mainThread]; e != nil {
		mainLast = e.At
		mainPreview = clip(oneLine(e.Text), 100)
	}
	out = append(out, MobileThreadItem{
		ID:            mainThread,
		Title:         "主对话 · Collie",
		LastAt:        mainLast,
		Subscribers:   []string{routerName},
		ActiveWorkers: activeByThread[mainThread],
		Preview:       mainPreview,
	})

	var others []MobileThreadItem
	for id, th := range sp.st.Threads {
		if id == "" || seen[id] {
			continue
		}
		seen[id] = true
		title := strings.TrimSpace(th.Title)
		if title == "" {
			title = id
		}
		lastAt := th.LastAt
		preview := ""
		if e := latestByThread[id]; e != nil {
			if e.At.After(lastAt) {
				lastAt = e.At
			}
			preview = clip(oneLine(e.Text), 100)
		}
		subs := slices.Clone(th.Subscribers)
		if subs == nil {
			subs = []string{}
		}
		active := activeByThread[id]
		if active == nil {
			active = []string{}
		}
		others = append(others, MobileThreadItem{
			ID:            id,
			Title:         title,
			LastAt:        lastAt,
			Subscribers:   subs,
			ActiveWorkers: active,
			Preview:       preview,
		})
	}
	sort.Slice(others, func(i, j int) bool { return others[i].LastAt.After(others[j].LastAt) })
	if len(others) > 60 {
		others = others[:60]
	}
	return append(out, others...)
}

func (s *Server) mobileBootstrap(w http.ResponseWriter, r *http.Request) {
	ctx := r.Context()
	sv := s.superState(ctx)
	ps := s.state(ctx)
	s.sup.mu.Lock()
	latestN := s.maxEntrySeqLocked()
	threads := s.buildMobileThreadsLocked()
	s.sup.mu.Unlock()

	hubName := "Collie Hub"
	if ms := s.herdr.Machines(); len(ms) > 0 && ms[0].Name != "" {
		hubName = ms[0].Name
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":       true,
		"hub_name": hubName,
		"version":  version,
		"latest_n": latestN,
		"super":    s.sup.mobileView(sv),
		"relay":    s.relayStatus(),
		"state":    ps,
		"threads":  threads,

		"addresses": s.addresses(r),
	})
}

// mobileSync returns only entries with sequence number > after_n plus current
// mutable state (resolved option picks, claps, pending, pinned, read watermark,
// workers, router, and machines) so reconnects over mobile networks are tiny.
func (s *Server) mobileSync(w http.ResponseWriter, r *http.Request) {
	afterN, _ := strconv.ParseInt(strings.TrimSpace(r.URL.Query().Get("after_n")), 10, 64)
	thread := strings.TrimSpace(r.URL.Query().Get("thread"))
	if thread == "" {
		thread = mainThread
	}

	ctx := r.Context()
	sv := s.superState(ctx)
	ps := s.state(ctx)

	sp := s.sup
	sp.mu.Lock()
	if err := sp.flushLocked(); err != nil {
		sp.mu.Unlock()
		fail(w, err)
		return
	}
	// Never advance the cursor across a truncated gap. A reconnect can span
	// both the working set and many pages of archived rows.
	var delta []*Entry
	err := loadRows(sp.db, `SELECT data FROM entries WHERE (thread=? OR (?='chat:main' AND thread='')) AND n>? ORDER BY n`,
		func(e *Entry) { delta = append(delta, e) }, thread, thread, afterN)
	if err != nil {
		sp.mu.Unlock()
		fail(w, err)
		return
	}
	resolvedPicks := map[string]*DecisionPick{}
	for _, e := range sp.st.Entries {
		if !e.Removed && !e.quietAsk() && (e.Thread == thread || (thread == mainThread && e.Thread == "")) && idNum(e.ID) <= afterN {
			if p := sp.mobilePickLocked(e); p != nil {
				resolvedPicks[e.ID] = p
			}
		}
	}
	clapsMap := sp.mobileClapsLocked()
	visible := sp.receiptEntriesLocked(delta, s.receiptMachines(), nil)
	rows := sp.mobileEntriesLocked(visible, clapsMap)
	latestN := afterN
	for _, e := range rows {
		latestN = max(latestN, idNum(e.ID))
	}
	sp.mu.Unlock()

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                 true,
		"thread":             thread,
		"after_n":            afterN,
		"latest_n":           latestN,
		"entries":            rows,
		"resolved_picks":     resolvedPicks,
		"claps":              clapsMap,
		"pending":            sv.Pending,
		"pinned":             sv.Pinned,
		"last_read_entry_id": sv.Read.ID,
		"router":             sv.Router,
		"relay":              s.relayStatus(),
		"workers":            sv.Workers,
		"machines":           ps.Machines,
		"agents":             ps.Agents,
	})
}

func (s *Server) mobileThreads(w http.ResponseWriter, r *http.Request) {
	s.sup.mu.Lock()
	threads := s.buildMobileThreadsLocked()
	s.sup.mu.Unlock()
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "threads": threads})
}

func (s *Server) mobileThreadDetail(w http.ResponseWriter, r *http.Request) {
	threadID := strings.TrimSpace(r.URL.Query().Get("id"))
	if threadID == "" {
		threadID = mainThread
	}
	sp := s.sup
	sp.flush()

	entries := threadEntries(sp.db, threadID)
	if len(entries) > 200 {
		entries = entries[:200]
	}
	for i, j := 0, len(entries)-1; i < j; i, j = i+1, j-1 {
		entries[i], entries[j] = entries[j], entries[i]
	}
	if entries == nil {
		entries = []*Entry{}
	}

	sp.mu.Lock()
	var workers []*Worker
	for _, wk := range sp.st.Workers {
		if wk == nil {
			continue
		}
		wth := wk.Thread
		if wth == "" {
			wth = mainThread
		}
		if wth == threadID {
			cp := *wk

			workers = append(workers, &cp)
		}
	}
	sp.mu.Unlock()
	if workers == nil {
		workers = []*Worker{}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":      true,
		"thread":  threadID,
		"entries": sp.mobileEntries(entries),
		"workers": workers,
	})
}

func (s *Server) mobilePaneSnapshot(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
	defer cancel()

	var info struct {
		Agent agentDetail `json:"agent"`
	}
	err := s.herdr.Call(ctx, "agent.get", map[string]any{"target": id}, &info)
	kind, status := "", "shell"
	if err == nil && info.Agent.Agent != nil {
		kind, status = *info.Agent.Agent, info.Agent.Status
		if status == "idle" && s.herdr.idleButAsking(ctx, id) {
			status = "blocked"
		}
	}

	var msgs []*Message
	structured := false
	if err == nil && kind != "" {
		if tr := s.transcriptFor("mob:"+id, id, info.Agent, map[string]*transcript{}); tr != nil {
			_ = tr.load(ctx, nil, true)
			msgs = tr.publicMessages()
			structured = true
		}
	}
	if msgs == nil {
		msgs = []*Message{}
	}

	screenText := ""
	if res, e := s.herdr.Read(ctx, id, "recent_unwrapped", "text", 250); e == nil {
		screenText = res.Text
	}

	asking := false
	var approval *Approval
	if res, e := s.herdr.Read(ctx, id, "detection", "text", 0); e == nil && screenAsks(res.Text) {
		asking = true
		ap := parseApproval(res.Text)
		approval = &ap
		status = "blocked"
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":          true,
		"pane_id":     id,
		"kind":        kind,
		"status":      status,
		"structured":  structured,
		"messages":    msgs,
		"screen_text": screenText,
		"asking":      asking,
		"approval":    approval,
	})
}

func (s *Server) mobilePaneAnswer(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	var body struct {
		Choice      string   `json:"choice"`
		ChoiceIndex *int     `json:"choice_index"`
		Keys        []string `json:"keys"`
	}
	if !decode(w, r, &body) {
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 6*time.Second)
	defer cancel()

	if len(body.Keys) > 0 {
		if err := s.herdr.Call(ctx, "pane.send_keys", map[string]any{"pane_id": id, "keys": body.Keys}, nil); err != nil {
			fail(w, err)
			return
		}

		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "picked": strings.Join(body.Keys, "+")})
		return
	}

	if strings.EqualFold(strings.TrimSpace(body.Choice), "esc") {
		if err := s.herdr.Call(ctx, "pane.send_keys", map[string]any{"pane_id": id, "keys": []string{"esc"}}, nil); err != nil {
			fail(w, err)
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true, "picked": "Esc"})
		return
	}

	rr, err := s.herdr.Read(ctx, id, "detection", "text", 0)
	if err != nil {
		fail(w, err)
		return
	}
	if !screenAsks(rr.Text) {
		writeJSON(w, http.StatusConflict, map[string]any{"error": "当前终端没有待确认的选项框"})
		return
	}
	ap := parseApproval(rr.Text)
	var chosen Choice
	found := false
	if body.ChoiceIndex != nil && *body.ChoiceIndex >= 0 && *body.ChoiceIndex < len(ap.Choices) {
		chosen = ap.Choices[*body.ChoiceIndex]
		found = true
	} else if strings.TrimSpace(body.Choice) != "" {
		chosen, found = pickChoice(ap, body.Choice)
	}
	if !found {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "未匹配到对应的确认选项"})
		return
	}

	var sendErr error
	if len(chosen.Keys) > 0 {
		sendErr = s.herdr.Call(ctx, "pane.send_keys", map[string]any{"pane_id": id, "keys": chosen.Keys}, nil)
	} else if chosen.Text != "" {
		sendErr = s.herdr.Call(ctx, "pane.send_text", map[string]any{"pane_id": id, "text": chosen.Text}, nil)
	} else {
		sendErr = s.herdr.Call(ctx, "pane.send_keys", map[string]any{"pane_id": id, "keys": []string{"enter"}}, nil)
	}
	if sendErr != nil {
		fail(w, sendErr)
		return
	}

	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "picked": chosen.Label})
}
