import { timingSafeEqual } from "node:crypto";
import { open } from "node:fs/promises";

const snapshotSize = 200;
const earlierPageSize = 120;
const jumpContextSize = 24;
const maxJumpRows = 10000;
const privacyPolicy = "connect-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; frame-src 'self' blob:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'";

async function readPrivateFile(path) {
  const file = await open(path, "r");
  try {
    const info = await file.stat();
    if (!info.isFile() || (info.mode & 0o077)) throw new Error("Preview inputs must be private files");
    return await file.readFile("utf8");
  } finally {
    await file.close();
  }
}

function respond(req, res, status, data) {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(req.method === "HEAD" ? undefined : JSON.stringify(data));
}

function searchChat(entries, params) {
  const query = (params.get("q") || "").trim();
  const terms = [...new Set(query.toLowerCase().split(/\s+/).filter(Boolean))];
  const limit = Math.min(50, Math.max(1, Number.parseInt(params.get("limit"), 10) || 30));
  const results = [];
  let total = 0;
  if (terms.length) {
    for (let i = entries.length - 1; i >= 0; i--) {
      const { id, role, at, text, options, removed } = entries[i];
      if (removed || (role !== "user" && role !== "collie")) continue;
      const summary = String(text || "").replace(/[\n\r]+/g, " ").replace(/\*\*|__|`/g, "").trim();
      const match = [summary, ...(options || [])].join(" ").toLowerCase();
      if (!terms.every((term) => match.includes(term))) continue;
      total++;
      if (results.length >= limit) continue;
      const start = Math.max(0, Math.min(match.indexOf(terms[0]) - 36, summary.length - 140));
      const end = start + 140;
      const snippet = (start ? "…" : "") + summary.slice(start, end) + (end < summary.length ? "…" : "");
      results.push({ id, role, at, snippet });
    }
  }
  return { query, results, total, has_more: total > results.length };
}

export async function openChatSnapshot(historyFile, passwordFile) {
  const [raw, passwordValue] = await Promise.all([readPrivateFile(historyFile), readPrivateFile(passwordFile)]);
  const password = passwordValue.trim();
  if (password.length < 24 || /\s/.test(password)) throw new Error("Preview password must have at least 24 non-whitespace characters");
  const credential = Buffer.from(Buffer.from(`preview:${password}`).toString("base64"));
  let history;
  try {
    history = JSON.parse(raw);
  } catch {
    throw new Error("Preview chat snapshot is invalid JSON");
  }
  const { entries, pending, pinned, read, captured_at } = history;
  if (!Array.isArray(entries) || !Array.isArray(pending) || !Array.isArray(pinned) ||
      entries.some((entry) => !entry || !/^e\d+$/.test(entry.id) || (entry.thread && entry.thread !== "chat:main"))) {
    throw new Error("Preview input must contain only main chat entries, pending and pinned");
  }
  const indexes = new Map(entries.map((entry, i) => [entry.id, i]));
  if (indexes.size !== entries.length) throw new Error("Preview chat snapshot has duplicate entry IDs");
  const latest = entries.findLast((entry) => !entry.removed && (entry.role === "user" || entry.role === "collie"))?.id || "";
  const snapshot = {
    entries: entries.slice(-snapshotSize),
    earlier: entries.length > snapshotSize,
    read: read || { id: latest, latest, first_unread: "", unread: 0 },
    pending,
    pinned,
  };
  const index = entries.map(({ id, text, at, tone, receipt }) => ({
    id, at, tone, text: String(text || "").split("\n", 1)[0], receipt: receipt?.state ? { state: receipt.state } : undefined,
  }));

  return {
    serve(req, res, url) {
      res.setHeader("Content-Security-Policy", privacyPolicy);
      res.setHeader("Referrer-Policy", "no-referrer");
      res.setHeader("X-Content-Type-Options", "nosniff");
      const supplied = Buffer.from(/^Basic\s+(\S+)$/i.exec(req.headers.authorization || "")?.[1] || "");
      if (supplied.length !== credential.length || !timingSafeEqual(supplied, credential)) {
        res.setHeader("WWW-Authenticate", 'Basic realm="Collie preview", charset="UTF-8"');
        respond(req, res, 401, { error: "此预览需要口令" });
        return true;
      }
      if (req.method !== "GET" && req.method !== "HEAD") {
        respond(req, res, 405, { error: "历史快照为只读" });
        return true;
      }
      const { pathname, searchParams } = url;
      if (pathname === "/__preview/history") {
        respond(req, res, 200, { entries: index, pending, captured_at });
        return true;
      }
      if (pathname === "/__preview/chat") {
        respond(req, res, 200, snapshot);
        return true;
      }
      if (pathname === "/__preview/chat/search") {
        respond(req, res, 200, searchChat(entries, searchParams));
        return true;
      }
      if (pathname !== "/__preview/chat/earlier") return false;
      const before = indexes.get(searchParams.get("before"));
      if (before === undefined) {
        respond(req, res, 400, { error: "找不到聊天分页起点" });
        return true;
      }
      const target = indexes.get(searchParams.get("until"));
      const start = target !== undefined && target < before
        ? Math.max(0, target - jumpContextSize, before - maxJumpRows)
        : Math.max(0, before - earlierPageSize);
      respond(req, res, 200, { entries: entries.slice(start, before), more: start > 0 });
      return true;
    },
  };
}
