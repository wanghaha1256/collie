package collie

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"testing"
	"time"
)

type isolatedProbeFixture struct {
	failAt, screen string
	events         []string
}

func (h *isolatedProbeFixture) start(context.Context, string, []string) (string, string, error) {
	h.events = append(h.events, "start")
	if h.failAt == "start" {
		return "probe-pane", "probe-ws", &HerdrError{Code: "agent_not_ready"}
	}
	return "probe-pane", "probe-ws", nil
}
func (h *isolatedProbeFixture) Call(ctx context.Context, method string, params any, out any) error {
	h.events = append(h.events, method)
	p := params.(map[string]any)
	if method == "workspace.close" && p["workspace_id"] == "probe-ws" {
		return nil
	}
	if method != "agent.get" || p["target"] != "probe-pane" {
		panic("unexpected operation")
	}
	if h.failAt == "get" || h.failAt == "read" {
		return &HerdrError{Code: "agent_not_found"}
	}
	return json.Unmarshal([]byte(`{"agent":{"agent":"agy","agent_status":"idle"}}`), out)
}
func (h *isolatedProbeFixture) Read(ctx context.Context, pane, source, format string, lines int) (ReadResult, error) {
	if pane != "probe-pane" {
		panic("wrong target")
	}
	h.events = append(h.events, "read")
	if h.failAt != "" && h.failAt != "poll" {
		if d, ok := ctx.Deadline(); !ok || time.Until(d) > time.Second {
			panic("unbounded read")
		}
	}
	if h.failAt == "read" {
		return ReadResult{}, errors.New("synthetic read failure")
	}
	if h.failAt == "poll" && len(h.events) == 3 {
		return ReadResult{}, nil
	}
	return ReadResult{Text: h.screen}, nil
}
func (h *isolatedProbeFixture) Prompt(ctx context.Context, pane, text string) error {
	if pane != "probe-pane" {
		panic("wrong target")
	}
	h.events = append(h.events, "prompt")
	return nil
}
func TestRouterFallbackProbeEarlyExit(t *testing.T) {
	const prefix = "[哈基米] agy 兼容检查失败：private detail"
	for _, tc := range []struct {
		at, screen string
		match      bool
	}{
		{"start", prefix, true}, {"get", "initial\n" + prefix, true}, {"", prefix, true}, {"poll", prefix, true}, {"get", "echo " + prefix, false}, {"read", prefix, false},
	} {
		t.Run("stage-"+tc.at, func(t *testing.T) {
			h := &isolatedProbeFixture{failAt: tc.at, screen: tc.screen}
			p := primaryRouterProbe{t.TempDir(), h, h.start}
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			defer cancel()
			err := p.probePrimaryRouter(ctx, routerLaunchConfig{Kind: "agy"})
			if err == nil || errors.Is(err, errProbeLauncher) != tc.match || strings.Contains(err.Error(), "private detail") {
				t.Fatal("unexpected diagnostic")
			}
			var he *HerdrError
			if !tc.match && (!errors.As(err, &he) || he.Code != "agent_not_found") {
				t.Fatal("lost original failure")
			}
			events := strings.Join(h.events, ",")
			if !strings.HasSuffix(events, "read,workspace.close") || strings.Count(events, "workspace.close") != 1 || strings.Contains(events, "prompt") != (tc.at == "poll") {
				t.Fatal(events)
			}
		})
	}
}
