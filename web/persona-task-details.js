(() => {
  "use strict";

  const taskPath = /^tasks\/(?:done\/)?[\w-]+\.md$/;
  const notePath = /^notes\/[\w-]+\.md$/;
  const decisionID = /^[a-z][a-z0-9:-]*$/i;
  const prerequisiteTypes = { task: "任务验收", pr: "PR 合并", person: "人工确认" };
  const prerequisiteStates = { waiting: ["attn", "未满足"], ready: ["ok", "已满足"], cancelled: ["off", "已取消"] };

  function pill(tone, label) {
    return `<span class="pill ${tone} persona-task-pill">${label}</span>`;
  }

  function httpsURL(raw) {
    if (!raw) return "";
    try {
      const url = new URL(raw);
      return url.protocol === "https:" && !url.username && !url.password ? url.href : "";
    } catch {
      return "";
    }
  }

  function memoryButton(path, label, esc, validPath = taskPath) {
    if (!path || !validPath.test(path)) return "";
    return `<button type="button" class="chip tp-chip" data-persona-task-link="${esc(path)}">${esc(label)}</button>`;
  }

  function evidenceLink(proof, esc) {
    if (!proof?.label) return "";
    if (proof.decision_id && decisionID.test(proof.decision_id)) {
      return `<a class="chip tp-chip" href="#/d/${encodeURIComponent(proof.decision_id)}">${esc(proof.label)}</a>`;
    }
    if (proof.note_path) return memoryButton(proof.note_path, proof.label, esc, notePath);
    if (proof.task_path) return memoryButton(proof.task_path, proof.label, esc);
    const url = httpsURL(proof.url);
    return url ? `<a class="chip tp-chip" href="${esc(url)}" target="_blank" rel="noopener noreferrer">${esc(proof.label)}</a>` : "";
  }

  function acceptanceHTML(acceptance, { esc, icon }) {
    const version = acceptance?.current_version;
    if (!version) return "";
    const report = acceptance.report?.version === version ? acceptance.report : null;
    const older = report ? acceptance.previous : acceptance.report || acceptance.previous;
    const previous = older?.version && older.version !== version ? older : null;
    const pending = Array.isArray(report?.unverified) ? report.unverified.filter(Boolean) : [];
    const evidence = (Array.isArray(report?.evidence) ? report.evidence : []).map((proof) => evidenceLink(proof, esc)).join("");
    const passed = report?.accepted === true && !pending.length;
    const status = passed ? pill("ok", "已验收") : pill("attn", "待验收");
    return `<section class="persona-task-section" data-persona-task-details="acceptance" aria-label="验收证据">
      <div class="persona-task-head">
        ${icon?.("list-checks") || ""}<strong>验收证据</strong>${status}
      </div>
      <div class="persona-task-meta"><span>当前任务版本</span><span class="mono">${esc(String(version))}</span></div>
      <dl class="persona-task-facts">
        <div><dt>结果</dt><dd>${esc(report?.result || "当前版本还没有验收结果")}</dd></div>
        ${pending.length ? `<div><dt>未验证</dt><dd>${pending.map((item) => esc(item)).join("、")}</dd></div>` : ""}
      </dl>
      ${evidence ? `<div class="tp-actions" aria-label="本版证据">${evidence}</div>` : ""}
      ${previous ? `<details class="persona-task-previous">
        <summary><span>上版回报 · ${esc(String(previous.version))}</span>${icon?.("chevron-down") || ""}</summary>
        <p>${esc(previous.result || "旧版结果")}</p>
      </details>` : ""}
    </section>`;
  }

  function prerequisiteHTML(prerequisite, { esc, icon }) {
    if (!prerequisite?.title) return "";
    const when = prerequisite.next_at?.slice(5, 16).replace("T", " ");
    const type = prerequisiteTypes[prerequisite.type] || "前置条件";
    const status = prerequisiteStates[prerequisite.status] || prerequisiteStates.waiting;
    const link = memoryButton(prerequisite.target_task, "查看前置任务", esc)
      || evidenceLink({ url: prerequisite.url, label: prerequisite.type === "pr" ? "查看 PR" : "查看依据" }, esc);
    return `<section class="persona-task-section" data-persona-task-details="prerequisite" aria-label="前置条件">
      <div class="persona-task-head">
        ${icon?.("clock") || ""}<strong>前置条件</strong>${pill(...status)}
      </div>
      <div class="persona-task-target"><span>${type}</span><strong>${esc(prerequisite.title)}</strong></div>
      <dl class="persona-task-facts">
        ${prerequisite.reason ? `<div><dt>原因</dt><dd>${esc(prerequisite.reason)}</dd></div>` : ""}
        ${when && status === prerequisiteStates.waiting ? `<div><dt>再查</dt><dd>${esc(when)}（Hub 时间）</dd></div>` : ""}
      </dl>
      ${link ? `<div class="tp-actions">${link}</div>` : ""}
    </section>`;
  }

  function render(followup, ui) {
    if (!followup) return "";
    return acceptanceHTML(followup.persona_acceptance, ui) + prerequisiteHTML(followup.persona_prerequisite, ui);
  }

  function handleClick(event, openTaskFile) {
    const section = event.target.closest("[data-persona-task-details]");
    if (!section) return false;
    const button = event.target.closest("[data-persona-task-link]");
    if (button) openTaskFile(button.dataset.personaTaskLink);
    return true;
  }

  window.colliePersonaTasks = { render, handleClick };
})();
