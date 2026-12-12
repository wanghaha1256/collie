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
	api("GET /api/mobile/bootstrap", s.mobileBootstrap)
	api("GET /api/mobile/sync", s.mobileSync)
	api("GET /api/mobile/threads", s.mobileThreads)
	api("GET /api/mobile/thread", s.mobileThreadDetail)
}

// Also expose the two pane handlers on NodeRoutes so remote machine panes work transparently!
func init() {}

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
		th := e.Thread
		if th == "" {
			th = mainThread
		}
		if e.Role == "user" || e.Role == "collie" || isVisibleTimelineEvent(e) {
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

	var relayView *RelayStatusView
	if s.relay != nil {
		rv := s.relay.Status()
		relayView = &rv
	}
	hubName := "Collie Hub"
	if ms := s.herdr.Machines(); len(ms) > 0 && ms[0].Name != "" {
		hubName = ms[0].Name
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"ok":        true,
		"hub_name":  hubName,
		"version":   version,
		"latest_n":  latestN,
		"super":     sv,
		"state":     ps,
		"threads":   threads,
		"relay":     relayView,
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
	latestN := s.maxEntrySeqLocked()
	memEntries := slices.Clone(sp.st.Entries)
	sp.mu.Unlock()

	var delta []*Entry
	resolvedPicks := map[string]*DecisionPick{}
	clapsMap := map[string]int{}

	var minMemN int64 = -1
	for _, e := range memEntries {
		if e == nil {
			continue
		}
		eThread := e.Thread
		if eThread == "" {
			eThread = mainThread
		}
		if eThread != thread {
			continue
		}
		n := idNum(e.ID)
		if minMemN < 0 || n < minMemN {
			minMemN = n
		}
		if n > afterN {
			cp := *e
			delta = append(delta, &cp)
		} else {
			if e.Pick != nil {
				resolvedPicks[e.ID] = e.Pick
			}
			if e.Claps > 0 {
				clapsMap[e.ID] = e.Claps
			}
		}
	}

	// If client's after_n is older than the in-memory 600-entry window, pull the gap from SQLite.
	if afterN > 0 && minMemN > afterN+1 && sp.db != nil {
		sp.flush()
		var olderGap []*Entry
		loadEntryRows(sp.db,
			`SELECT data, claps FROM entries WHERE (thread = ? OR (? = 'chat:main' AND thread = '')) AND n > ? AND n < ? ORDER BY n ASC LIMIT 400`,
			func(e *Entry) { olderGap = append(olderGap, e) },
			thread, thread, afterN, minMemN,
		)
		if len(olderGap) > 0 {
			delta = append(olderGap, delta...)
		}
	}
	if delta == nil {
		delta = []*Entry{}
	}

	writeJSON(w, http.StatusOK, map[string]any{
		"ok":                 true,
		"thread":             thread,
		"after_n":            afterN,
		"latest_n":           latestN,
		"entries":            delta,
		"resolved_picks":     resolvedPicks,
		"claps":              clapsMap,
		"pending":            sv.Pending,
		"pinned":             sv.Pinned,
		"last_read_entry_id": sv.LastReadEntryID,
		"router":             sv.Router,
		"workers":            sv.Workers,
		"machines":           ps.Machines,
		"agents":             ps.Agents,
		"relay":              sv.Relay,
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
			slimEndedWorkerView(&cp)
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
		"entries": entries,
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
			tr.openTail()
			msgs = tr.view()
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
		if s.sup != nil {
			s.sup.touchPaneActivity(id)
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
	if s.sup != nil {
		s.sup.touchPaneActivity(id)
	}
	writeJSON(w, http.StatusOK, map[string]any{"ok": true, "picked": chosen.Label})
}
