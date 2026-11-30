(() => {
  function render(context, { esc }) {
    if (!context?.task || !context?.operation || !context?.next) return "";
    return `<section class="persona-approval-context" aria-label="审批影响" data-persona-approval>
      <dl>
        <dt>所属任务</dt><dd>${esc(context.task)}</dd>
        <dt>本次操作</dt><dd>${esc(context.operation)}</dd>
        <dt>允许后</dt><dd>${esc(context.next)}</dd>
        ${context.deny ? `<dt>拒绝后</dt><dd>${esc(context.deny)}</dd>` : ""}
      </dl>
    </section>`;
  }

  window.colliePersonaApproval = { render };
})();
