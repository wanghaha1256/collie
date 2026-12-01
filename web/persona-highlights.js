(() => {
  const kinds = {
    all: { label: "全部", icon: "messages-square" },
    pending: { label: "待你处理", icon: "message-square-dot", tone: "attn" },
    failed: { label: "失败", icon: "circle-alert", tone: "info" },
    delivered: { label: "交付", icon: "circle-check", tone: "info" },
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

  function mount({ menu, menuTrigger, icon, getEntries, getPending, jump, pendingRowHTML, narrow }) {
    const menuItem = document.createElement("button");
    menuItem.type = "button";
    menuItem.textContent = "重点回合";
    menuItem.setAttribute("aria-haspopup", "dialog");
    menuItem.setAttribute("aria-controls", "persona-highlights");
    menu.prepend(menuItem);

    const dialog = document.createElement("dialog");
    dialog.id = "persona-highlights";
    dialog.className = "sheet";
    dialog.setAttribute("aria-labelledby", "persona-highlights-title");
    dialog.innerHTML = `<form method="dialog">
      <header class="sheet-head"><h3 id="persona-highlights-title">重点回合</h3>
        <button class="icon-btn" value="close" aria-label="关闭" title="关闭" autofocus>${icon("x")}</button>
      </header>
      <div class="field" data-highlight-filters hidden></div>
      <div class="sheet-body"><div class="field" data-highlight-list></div></div>
    </form>`;
    document.body.append(dialog);
    const filters = dialog.querySelector("[data-highlight-filters]");
    const list = dialog.querySelector("[data-highlight-list]");
    const filterRail = window.collieInboxFilters.bind(filters, narrow);
    const empty = (text) => `<div class="empty-row" role="status">${text}</div>`;
    let selected = "all";
    let rows = [];
    let request = 0;

    function renderRows() {
      const matches = selected === "all" ? rows : rows.filter((row) => row.kind === selected);
      list.innerHTML = matches.length ? matches.map(({ id, kind, title, at }) => {
        const label = kinds[kind].label;
        const lead = kind === "pending" ? '<span class="pending-dot"></span>'
          : `<span class="pending-pin-ico" title="${label}">${icon(kinds[kind].icon)}</span>`;
        return pendingRowHTML({ id, summary: title, at }, lead + `<span class="visually-hidden">${label}</span>`);
      }).join("") : empty(selected === "all" ? "没有重点回合" : `没有${kinds[selected].label}的回合`);
      list.parentElement.scrollTop = 0;
    }

    async function openHighlights() {
      const seq = ++request;
      selected = "all";
      filters.hidden = true;
      list.innerHTML = empty("正在加载重点回合…");
      if (!dialog.open) dialog.showModal();
      try {
        const entries = await getEntries();
        if (seq !== request || !dialog.open) return;
        rows = collect(entries, getPending());
        const counts = { all: rows.length, pending: 0, failed: 0, delivered: 0 };
        for (const { kind } of rows) counts[kind]++;
        const options = Object.entries(kinds).map(([key, kind]) => ({
          key, ...kind, count: counts[key], tone: counts[key] ? kind.tone : "",
        }));
        const { filterRailHTML, filterChipsHTML } = window.collieExt;
        filters.innerHTML = filterRailHTML("highlights", filterChipsHTML("筛选重点回合", options, selected));
        filters.hidden = false;
        filterRail.mount();
        renderRows();
      } catch {
        if (seq !== request || !dialog.open) return;
        list.innerHTML = empty("重点回合加载失败") + '<button type="button" class="btn" data-highlight-retry>重试</button>';
      }
    }

    menuItem.addEventListener("click", openHighlights);
    dialog.addEventListener("click", (e) => {
      const button = e.target.closest("button");
      if (button?.hasAttribute("data-highlight-retry")) { openHighlights(); return; }
      if (button?.dataset.inboxSub) {
        const current = filters.querySelector(".on");
        current?.classList.remove("on");
        current?.removeAttribute("aria-current");
        selected = button.dataset.inboxSub;
        button.classList.add("on");
        button.setAttribute("aria-current", "true");
        renderRows();
      }
      if (button?.dataset.gotoPending) {
        dialog.close();
        jump(button.dataset.gotoPending);
      }
    });
    dialog.addEventListener("close", () => menuTrigger.focus({ preventScroll: true }));
  }

  window.colliePersonaHighlights = { mount };
})();
