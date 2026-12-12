package collie

import (
	"context"
	"errors"
	"fmt"
	"os"
	"slices"
	"strings"
	"time"
)

// Isolated compatibility adapter. No timer, live CLI route or Router state
// mutation. Only the workspace returned by this invocation can be closed.
type probeTransport interface {
	Call(context.Context, string, any, any) error
	Read(context.Context, string, string, string, int) (ReadResult, error)
	Prompt(context.Context, string, string) error
}
type primaryRouterProbe struct {
	dir       string
	transport probeTransport
	start     func(context.Context, string, []string) (string, string, error)
}

func (sp *Super) plusProbe() primaryRouterProbe {
	return primaryRouterProbe{sp.dir, sp.s.herdr, func(ctx context.Context, dir string, args []string) (string, string, error) {
		return sp.s.startAgentAs(ctx, "", "agy", fallbackProbeName, dir, fallbackProbeLabel, nil, args)
	}}
}

type routerLaunchConfig struct {
	Kind, Model, Effort string
	Args                []string
	AskPermissions      bool
}

var errProbeScreen = errors.New("probe reported a terminal error")

const fallbackProbeName = "collie-fallback-probe"
const fallbackProbeLabel = "collie · fallback probe"

var errProbeLauncher = errors.New("agy 兼容检查失败，探针未能启动。请检查本机 CLI 版本与启动器。")

func probeLauncherFailed(screen string) bool {
	for _, line := range strings.Split(screen, "\n") {
		if strings.HasPrefix(strings.TrimSpace(line), "[哈基米] agy 兼容检查失败：") {
			return true
		}
	}
	return false
}

// Use the exact startAgent/Herdr path, shell, trust setup and model flags used
// by Router, but in a temporary directory with no Router instructions or tools.
func (sp *primaryRouterProbe) probePrimaryRouter(ctx context.Context, cfg routerLaunchConfig) (result error) {
	if cfg.Kind != "agy" {
		return errors.New("primary router is no longer Antigravity")
	}
	dir, err := os.MkdirTemp(sp.dir, "fallback-probe-")
	if err != nil {
		return err
	}
	defer os.RemoveAll(dir)
	args := append(slices.Clone(cfg.Args), modelArgs("antigravity", cfg.Model, cfg.Effort)...)
	args = withBypass(args, "antigravity", cfg.AskPermissions)
	pane, ws, err := sp.start(ctx, dir, args)
	defer func() {
		cctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		// A launcher can exit before Herdr registers the agent. Check the
		// dedicated pane while it still exists, without persisting raw output.
		var he *HerdrError
		if pane != "" && errors.As(result, &he) && (he.Code == "agent_not_found" || he.Code == "agent_not_ready") {
			readCtx, stop := context.WithTimeout(cctx, time.Second)
			rr, readErr := sp.transport.Read(readCtx, pane, "recent", "text", 80)
			stop()
			if readErr == nil && probeLauncherFailed(rr.Text) {
				result = errProbeLauncher
			}
		}
		if ws != "" {
			_ = sp.transport.Call(cctx, "workspace.close", map[string]any{"workspace_id": ws}, nil)
		}
	}()
	if err != nil {
		return err
	}
	if pane == "" || ws == "" {
		return errors.New("missing probe pane")
	}
	// The nonce is assembled by the model so the prompt echoed in the terminal
	// cannot itself satisfy the success check. Wait for a completed idle turn.
	nonce := fmt.Sprintf("%x", time.Now().UnixNano())
	marker := "COLLIE_PROBE_OK_" + nonce
	prompt := "Health check only. Do not use tools, files, or collie commands. Reply with exactly the concatenation of COLLIE_PROBE_OK_ and " + nonce + "."
	// agent.start accepts the launch before the CLI has registered its TUI.
	// Normal Router delivery waits for readiness on a later tick; a standalone
	// probe must explicitly wait, without sending input to an unready shell.
	if err := sp.waitFallbackProbeReady(ctx, pane); err != nil {
		return err
	}
	if err := sp.transport.Prompt(ctx, pane, prompt); err != nil {
		return err
	}

	ticker := time.NewTicker(time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-ticker.C:
			rr, err := sp.transport.Read(ctx, pane, "recent", "text", 80)
			if err != nil {
				return err
			}
			if probeLauncherFailed(rr.Text) {
				return errProbeLauncher
			}
			if msg, _ := routerScreenError(rr.Text, false); msg != "" {
				return errProbeScreen
			}
			var info struct {
				Agent Agent `json:"agent"`
			}
			if err := sp.transport.Call(ctx, "agent.get", map[string]any{"target": pane}, &info); err != nil {
				return err
			}
			if (info.Agent.AgentStatus == "idle" || info.Agent.AgentStatus == "done") && strings.Contains(rr.Text, marker) {
				return nil
			}
			if info.Agent.AgentStatus == "blocked" {
				return errors.New("Antigravity probe blocked on a dialog")
			}
		}
	}
}

func (sp *primaryRouterProbe) waitFallbackProbeReady(ctx context.Context, pane string) error {
	for {
		var info struct {
			Agent Agent `json:"agent"`
		}
		if err := sp.transport.Call(ctx, "agent.get", map[string]any{"target": pane}, &info); err != nil {
			return err
		}
		rr, err := sp.transport.Read(ctx, pane, "recent", "text", 80)
		if err != nil {
			return err
		}
		if probeLauncherFailed(rr.Text) {
			return errProbeLauncher
		}
		if msg, _ := routerScreenError(rr.Text, false); msg != "" {
			return errProbeScreen
		}
		if info.Agent.AgentStatus == "blocked" {
			return errors.New("Antigravity probe blocked during startup")
		}
		if info.Agent.Agent != nil && (info.Agent.Ready || info.Agent.AgentStatus == "idle" || info.Agent.AgentStatus == "done") {
			return nil
		}
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-time.After(250 * time.Millisecond):
		}
	}
}
