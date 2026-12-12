package collie

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestMobileBootstrapAndDeltaSync(t *testing.T) {
	dir := t.TempDir()
	srv := &Server{
		herdr: newHerdr(dir+"/missing.sock", "macbook", dir),
		token: "master-token",
		home:  dir,
	}
	sup, err := newSuper(srv, dir)
	if err != nil {
		t.Fatalf("newSuper: %v", err)
	}
	defer sup.db.Close()
	srv.sup = sup
	srv.auths = newAuth(sup.db, srv.token)

	ts := httptest.NewServer(srv.Routes())
	defer ts.Close()

	// Pair a mobile phone using a standard browser pairing code + want_token=true.
	code, _ := srv.auths.newCode("browser")
	pairBody, _ := json.Marshal(map[string]any{
		"code":       code,
		"kind":       "browser",
		"name":       "Pixel 9 Pro",
		"os":         "Android 15",
		"want_token": true,
	})
	pairResp, err := http.Post(ts.URL+"/api/pair", "application/json", bytes.NewReader(pairBody))
	if err != nil {
		t.Fatalf("pair mobile: %v", err)
	}
	var pairOut struct {
		OK    bool   `json:"ok"`
		Token string `json:"token"`
	}
	_ = json.NewDecoder(pairResp.Body).Decode(&pairOut)
	pairResp.Body.Close()
	if !pairOut.OK || pairOut.Token == "" {
		t.Fatalf("expected paired mobile token, got %+v", pairOut)
	}

	// Post initial Collie decision reply e1.
	e1, _ := sup.Reply(mainThread, "测试通过，是否发布？", "", []string{"发布", "取消"}, false)
	n1 := idNum(e1.ID)

	// Bootstrap on mobile.
	reqBoot, _ := http.NewRequest("GET", ts.URL+"/api/mobile/bootstrap", nil)
	reqBoot.Header.Set("Authorization", "Bearer "+pairOut.Token)
	respBoot, err := http.DefaultClient.Do(reqBoot)
	if err != nil {
		t.Fatalf("bootstrap: %v", err)
	}
	var bootOut struct {
		OK      bool `json:"ok"`
		LatestN int64 `json:"latest_n"`
		Super   superView `json:"super"`
	}
	_ = json.NewDecoder(respBoot.Body).Decode(&bootOut)
	respBoot.Body.Close()
	if !bootOut.OK || bootOut.LatestN != n1 || len(bootOut.Super.Pending) != 1 {
		t.Fatalf("unexpected bootstrap response: %+v", bootOut)
	}

	// Now pick option on desktop (mutates e1.Pick without changing e1's ID) and add a new reply e2!
	sayBody, _ := json.Marshal(map[string]any{
		"text": "发布",
		"re":   e1.ID,
		"pick": true,
	})
	sayReq, _ := http.NewRequest("POST", ts.URL+"/api/super/say", bytes.NewReader(sayBody))
	sayReq.Header.Set("Authorization", "Bearer "+srv.token)
	sayReq.Header.Set("Content-Type", "application/json")
	sayResp, _ := http.DefaultClient.Do(sayReq)
	sayResp.Body.Close()

	e2, _ := sup.Reply(mainThread, "已开始发布流水线。", e1.ID, nil, false)

	// Delta sync from after_n = n1: should return ONLY e2 in entries AND e1 in resolved_picks!
	syncReq, _ := http.NewRequest("GET", ts.URL+"/api/mobile/sync?after_n="+jsonNumber(n1), nil)
	syncReq.Header.Set("Authorization", "Bearer "+pairOut.Token)
	syncResp, err := http.DefaultClient.Do(syncReq)
	if err != nil {
		t.Fatalf("sync: %v", err)
	}
	var syncOut struct {
		OK            bool                     `json:"ok"`
		Entries       []*Entry                 `json:"entries"`
		ResolvedPicks map[string]*DecisionPick `json:"resolved_picks"`
		Pending       []PendingItem            `json:"pending"`
	}
	_ = json.NewDecoder(syncResp.Body).Decode(&syncOut)
	syncResp.Body.Close()

	if !syncOut.OK || len(syncOut.Entries) != 1 || syncOut.Entries[0].ID != e2.ID {
		t.Fatalf("expected delta sync to contain only e2 (%s), got %+v", e2.ID, syncOut.Entries)
	}
	if syncOut.ResolvedPicks[e1.ID] == nil || syncOut.ResolvedPicks[e1.ID].Text != "发布" {
		t.Fatalf("expected resolved_picks[%s] = 发布, got %+v", e1.ID, syncOut.ResolvedPicks)
	}
	if len(syncOut.Pending) != 0 {
		t.Fatalf("expected pending cleared after pick, got %+v", syncOut.Pending)
	}
}

func jsonNumber(n int64) string {
	b, _ := json.Marshal(n)
	return string(b)
}
