(() => {
  const preview = window.__colliePersonaPreview;
  if (!preview) return;
  preview.feature = (name) => preview.enabled && (!preview.scenario || preview.scenario === name);
  preview.addHistory = (earlier) => {
    earlier.splice(3, 0, {
      id: "e67", role: "event", thread: "chat:main", tone: "error",
      text: "订单分页回归失败：同秒写入时列表出现重复订单",
      at: earlier[2].at,
      receipt: { state: "failed", reason: "回归未通过" },
    });
    preview.earlier = earlier;
  };
  preview.addTaskDetails = (followup, files, memFile, now) => {
    const reportPath = "notes/e2e-linux-v3.md";
    files.push(memFile(reportPath, "# Linux 回归记录 · 第 3 版\n\n模拟证据。44 条检查已跑完，41 条通过。\n\n- 3 条截图差异待复核。\n- Android 弱网重试还未验证。", 25));
    const test = followup["tasks/e2e-linux.md"];
    test.version = 3;
    test.persona_acceptance = {
      current_version: "第 3 版",
      report: {
        version: "第 3 版",
        result: "44 条检查已跑完，41 条通过。",
        unverified: ["3 条截图差异待复核", "Android 弱网重试"],
        evidence: [{ label: "打开本轮回归记录", note_path: reportPath }],
      },
      previous: { version: "第 2 版", result: "旧提交的 38 条检查通过。当前版本需重新验收。" },
    };
    followup["tasks/v1.4-release.md"].persona_prerequisite = {
      type: "task", status: "waiting", title: "在 Linux 上跑一遍 e2e 回归",
      reason: "移动端回归通过后再开 v1.4 发布 PR。",
      target_task: "tasks/e2e-linux.md",
      next_at: new Date(now + 30 * 60_000).toISOString(),
    };
  };
  preview.addApprovalContext = (approvals) => {
    const approval = approvals["w3:p1"];
    approval.mark = { label: "运行命令", tone: "attn" };
    approval.persona_context = {
      task: "v1.4 发布 · 订单分页回归",
      operation: "在 devbox 的 shop-api 目录运行订单测试",
      next: "Codex 继续回归，将通过数和失败详情附到验收记录。",
      deny: "保留当前进度，等你指定可运行的检查。",
    };
  };
})();
