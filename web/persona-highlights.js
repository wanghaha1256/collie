(() => {
  const kinds = {
    all: { label: "全部" },
    pending: { label: "待你处理", tone: "attn" },
    failed: { label: "失败", tone: "bad" },
    delivered: { label: "交付", tone: "ok" },
  };

  function collect(entries, pending) {
    const waiting = new Set(pending.map(({ id }) => id));
    const rows = [];
    for (const entry of entries) {
      if (!entry.id) continue;
      const kind = waiting.has(entry.id) ? "pending"
        : entry.receipt?.state === "failed" || entry.tone === "error" ? "failed"
        : entry.tone === "done" ? "delivered" : "";
      if (!kind) continue;
      const raw = String(entry.text || kinds[kind].label);
      const title = raw.split("\n")[0].replaceAll("**", "").replaceAll("`", "").trim();
      rows.push({ id: entry.id, kind, title: title || kinds[kind].label, at: entry.at });
    }
    return rows.reverse();
  }

  function mount({ host, menu, menuTrigger, icon, esc, getEntries, getPending, jump, formatTime }) {
    const trigger = document.createElement("button");
    trigger.type = "button";
    trigger.className = "icon-btn persona-highlights-trigger";
    trigger.title = "重点回合";
    trigger.setAttribute("aria-label", "重点回合");
    trigger.setAttribute("aria-haspopup", "dialog");
    trigger.setAttribute("aria-controls", "persona-highlights");
    trigger.innerHTML = icon("scroll-text");
    host.before(trigger);

    const menuItem = document.createElement("button");
    menuItem.type = "button";
    menuItem.className = "persona-highlights-menu-item";
    menuItem.textContent = trigger.title;
    menuItem.setAttribute("aria-haspopup", "dialog");
    menuItem.setAttribute("aria-controls", "persona-highlights");
    menu.prepend(menuItem);

    const dialog = document.createElement("dialog");
    dialog.id = "persona-highlights";
    dialog.className = "sheet persona-highlights";
    dialog.setAttribute("aria-labelledby", "persona-highlights-title");
    dialog.innerHTML = `
      <header class="sheet-head"><h3 id="persona-highlights-title">重点回合</h3></header>
      <div class="sheet-body">
        <div class="side-chips persona-highlight-filters" role="group" aria-label="按回合状态筛选"></div>
        <ul class="persona-highlight-list" aria-label="可跳转的回合"></ul>
        <p class="persona-highlight-empty" role="status" hidden>这一类还没有回合。</p>
      </div>
      <footer class="sheet-foot"><button type="button" class="btn" data-highlight-close>关闭</button></footer>`;
    document.body.append(dialog);
    const filters = dialog.querySelector(".persona-highlight-filters");
    const list = dialog.querySelector(".persona-highlight-list");
    const empty = dialog.querySelector(".persona-highlight-empty");
    let selected = "all";
    let rows = [];

    function render() {
      filters.innerHTML = Object.entries(kinds).map(([kind, { label }]) => {
        const count = kind === "all" ? rows.length : rows.filter((row) => row.kind === kind).length;
        return `<button type="button" class="${kind === selected ? "on" : ""}" data-highlight-kind="${kind}" aria-pressed="${kind === selected}">${label}<span class="k">${count}</span></button>`;
      }).join("");
      const matches = rows.filter((row) => selected === "all" || row.kind === selected);
      empty.hidden = !!matches.length;
      list.innerHTML = matches.map(({ id, kind, title, at }) =>
        `<li><button type="button" class="persona-highlight-row" data-highlight-entry="${esc(id)}">
          <span class="pill ${kinds[kind].tone}">${kinds[kind].label}</span>
          <span class="persona-highlight-text">${esc(title)}</span><span class="persona-highlight-time">${esc(at ? formatTime(at) : "")}</span>
        </button></li>`
      ).join("");
    }

    function openHighlights() {
      selected = "all";
      rows = collect(getEntries(), getPending());
      render();
      dialog.showModal();
    }
    trigger.addEventListener("click", openHighlights);
    menuItem.addEventListener("click", openHighlights);
    dialog.addEventListener("click", (e) => {
      const button = e.target.closest("button");
      if (button?.hasAttribute("data-highlight-close")) dialog.close();
      if (button?.dataset.highlightKind) {
        selected = button.dataset.highlightKind;
        render();
        filters.querySelector('[aria-pressed="true"]').focus();
      }
      if (button?.dataset.highlightEntry) {
        dialog.close();
        jump(button.dataset.highlightEntry);
      }
    });
    dialog.addEventListener("close", () => {
      const opener = trigger.getClientRects().length ? trigger : menuTrigger;
      opener.focus({ preventScroll: true });
    });
  }

  window.colliePersonaHighlights = { mount };
})();
