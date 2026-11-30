(() => {
  "use strict";

  const sampleText = "继续修订单分页偶发失败，补一轮 Android 回归。";
  const sampleTask = {
    title: "v1.4 发布 · 订单分页回归",
    taskId: "tasks/v1.4-release.md",
    worker: "fix-flaky-test",
    kind: "Codex",
    machine: "devbox",
    status: "正在做",
    source: "这条补充要求属于已登记的分页回归任务",
    href: "#/p/w5%3Ap1",
  };

  function seededMatch(text) {
    if (!window.__colliePersonaPreview?.enabled || text.trim() !== sampleText) return null;
    return sampleTask;
  }

  function mount({ form, input, findMatch = seededMatch }) {
    if (!window.__colliePersonaPreview?.enabled) return;

    const dialog = document.createElement("dialog");
    dialog.className = "sheet ask persona-dispatch";
    dialog.id = "persona-dispatch";
    dialog.setAttribute("aria-labelledby", "persona-dispatch-title");
    dialog.setAttribute("aria-describedby", "persona-dispatch-intro");
    dialog.innerHTML = `
      <form method="dialog">
        <header class="sheet-head"><h3 id="persona-dispatch-title"></h3></header>
        <div class="sheet-body">
          <p id="persona-dispatch-intro" class="ask-text"></p>
          <div class="persona-dispatch-match">
            <div class="persona-dispatch-task">
              <strong data-match-title></strong>
              <span class="pill info" data-match-status></span>
            </div>
            <p class="mono" data-match-id></p>
            <p data-match-worker></p>
            <p data-match-source></p>
          </div>
          <div class="field" data-dispatch-reason hidden>
            <label for="persona-dispatch-reason">为什么要另开一项？</label>
            <textarea id="persona-dispatch-reason" rows="2" maxlength="180"
              placeholder="例如：需要另一位 Agent 独立验证"></textarea>
            <span class="form-error" data-reason-error role="alert" hidden>请写下另开的原因。</span>
          </div>
        </div>
        <footer class="sheet-foot">
          <button type="button" class="btn primary" data-dispatch-continue>继续原任务</button>
          <button type="button" class="btn" data-dispatch-separate>另开一项</button>
          <button type="submit" class="btn primary" data-dispatch-confirm hidden>确认另开</button>
          <a class="btn primary" data-dispatch-open hidden>打开原会话</a>
          <button type="button" class="btn ghost" data-dispatch-back hidden>返回选择</button>
          <button type="button" class="btn ghost" data-dispatch-close>取消</button>
        </footer>
      </form>`;
    document.body.append(dialog);

    const find = (selector) => dialog.querySelector(selector);
    const title = find("#persona-dispatch-title");
    const intro = find("#persona-dispatch-intro");
    const reasonField = find("[data-dispatch-reason]");
    const reason = find("#persona-dispatch-reason");
    const reasonError = find("[data-reason-error]");
    const continueButton = find("[data-dispatch-continue]");
    const separateButton = find("[data-dispatch-separate]");
    const confirmButton = find("[data-dispatch-confirm]");
    const openWorker = find("[data-dispatch-open]");
    const backButton = find("[data-dispatch-back]");
    const closeButton = find("[data-dispatch-close]");

    function choose() {
      title.textContent = "这项任务已经有人在做";
      intro.textContent = "这次派活先停在这里，你可以把补充要求交给原 Agent。";
      reasonField.hidden = true;
      reasonError.hidden = true;
      continueButton.hidden = separateButton.hidden = false;
      confirmButton.hidden = openWorker.hidden = backButton.hidden = true;
      closeButton.textContent = "取消";
    }

    function showResult(continued) {
      title.textContent = continued ? "已选择继续原任务" : "已选择另开一项";
      intro.textContent = continued
        ? "模拟结果。补充要求仍保留在 Collie 输入框，可以打开原会话查看已有进展。"
        : "模拟结果。保留原任务进度，新任务会单独跟进。";
      reasonField.hidden = true;
      continueButton.hidden = separateButton.hidden = confirmButton.hidden = true;
      backButton.hidden = true;
      openWorker.hidden = !continued || !openWorker.hasAttribute("href");
      closeButton.textContent = "完成";
      (openWorker.hidden ? closeButton : openWorker).focus();
    }

    continueButton.addEventListener("click", () => showResult(true));
    separateButton.addEventListener("click", () => {
      title.textContent = "另开一项";
      intro.textContent = "原任务会继续。写下新任务要单独完成的事。";
      reasonField.hidden = confirmButton.hidden = backButton.hidden = false;
      continueButton.hidden = separateButton.hidden = true;
      reason.focus();
    });
    backButton.addEventListener("click", () => { choose(); continueButton.focus(); });
    reason.addEventListener("input", () => { reasonError.hidden = true; });
    dialog.querySelector("form").addEventListener("submit", (event) => {
      event.preventDefault();
      if (confirmButton.hidden) return;
      if (!reason.value.trim()) {
        reasonError.hidden = false;
        reason.focus();
        return;
      }
      showResult(false);
    });
    openWorker.addEventListener("click", () => dialog.close());
    closeButton.addEventListener("click", () => dialog.close());
    dialog.addEventListener("click", (event) => { if (event.target === dialog) dialog.close(); });

    form.addEventListener("submit", (event) => {
      const match = findMatch(input.value);
      if (!match) return;
      event.preventDefault();
      event.stopImmediatePropagation();
      if (dialog.open) return;
      find("[data-match-title]").textContent = match.title;
      find("[data-match-id]").textContent = match.taskId;
      find("[data-match-status]").textContent = match.status;
      find("[data-match-worker]").textContent = [match.worker, match.kind, match.machine].filter(Boolean).join(" · ");
      find("[data-match-source]").textContent = match.source;
      if (/^#\/(p|h)\/.+/.test(match.href)) openWorker.setAttribute("href", match.href);
      else openWorker.removeAttribute("href");
      reason.value = "";
      choose();
      dialog.showModal();
      continueButton.focus();
    }, { capture: true });
  }

  window.colliePersonaDispatch = { mount, seededMatch, sampleText };
})();
