import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { openChatSnapshot } from "./persona-top5-history.mjs";

const { values } = parseArgs({
  options: {
    port: { type: "string", short: "p", default: "18803" },
    "hub-port": { type: "string", default: "18804" },
    "history-file": { type: "string" },
    "history-password-file": { type: "string" },
    help: { type: "boolean", short: "h" },
  },
});

if (values.help) {
  console.log("Usage: node scripts/demo/persona-top5-server.mjs [--port 18803] [--hub-port 18804] [--history-file <file> --history-password-file <file>]");
  process.exit(0);
}

function portNumber(value) {
  const port = Number(value);
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error("Invalid loopback port");
  return port;
}

const hub = `http://127.0.0.1:${portNumber(values["hub-port"])}`;
const modules = ["task-details", "dispatch", "highlights", "approval"];
const demoFiles = {
  "/__preview/demo.js": "demo.js",
  "/__preview/fixtures.js": "persona-top5-fixtures.js",
  "/demo-qr.png": "demo-qr.png",
};
const sampleImages = new Set(["agent.webp", "screen.webp", "hero-dark.webp", "hero-light.webp", "architecture-light.svg"]);
const type = (path) => {
  if (path.endsWith(".png")) return "image/png";
  if (path.endsWith(".webp")) return "image/webp";
  if (path.endsWith(".svg")) return "image/svg+xml";
  return "text/javascript; charset=utf-8";
};

const historyFile = values["history-file"];
const passwordFile = values["history-password-file"];
if (Boolean(historyFile) !== Boolean(passwordFile)) throw new Error("Both snapshot files are required");
const history = historyFile ? await openChatSnapshot(historyFile, passwordFile) : null;

async function page(path, enabled, scenario) {
  const response = await fetch(hub + path);
  if (!response.ok) throw new Error(`Collie returned HTTP ${response.status}`);
  const html = await response.text();
  const marker = '<script src="/app.js"></script>';
  if (!html.includes(marker)) throw new Error("Collie script entry is missing");
  const css = modules.filter((name) => name !== "highlights").map((name) => `<link rel="stylesheet" href="/persona-${name}.css">`).join("\n");
  const badge = '<style>.persona-preview-badge{flex:none;text-align:right;color:var(--t-secondary);background:var(--bg);border-top:var(--bw) solid var(--line);padding:5px max(12px,env(safe-area-inset-right)) max(5px,env(safe-area-inset-bottom));font-size:var(--fs-small)}</style>';
  const available = ["acceptance", "dispatch", "prerequisite", "highlights", "approval"];
  const activeScenario = history ? "highlights" : available.includes(scenario) ? scenario : "";
  const fixtures = `<script>window.__colliePersonaPreview={enabled:${enabled},scenario:${JSON.stringify(activeScenario)},realHistory:${Boolean(history)}}</script>
<script src="/__preview/fixtures.js"></script>
<script src="/__preview/demo.js"></script>`;
  const scripts = modules.map((name) => `<script src="/persona-${name}.js"></script>`).join("\n");
  return html.replace("</head>", `${css}\n${badge}\n</head>`).replace(marker, `${fixtures}\n${scripts}\n${marker}`);
}

createServer(async (req, res) => {
  try {
    const url = new URL(req.url, "http://localhost");
    const { pathname } = url;
    res.setHeader("Cache-Control", "no-store");
    if (history && history.serve(req, res, url)) return;
    if (!["GET", "HEAD"].includes(req.method) || /^\/(?:api|wb-proxy|preview)(?:\/|$)/.test(pathname) || pathname === "/sw.js") {
      res.writeHead(404).end();
      return;
    }
    if (pathname === "/" || pathname === "/index.html") {
      const html = await page(pathname, url.searchParams.get("variant") !== "baseline", url.searchParams.get("scenario"));
      res.writeHead(200, { "Content-Type": "text/html; charset=utf-8" }).end(html);
      return;
    }
    if (Object.hasOwn(demoFiles, pathname)) {
      const bytes = await readFile(fileURLToPath(new URL(demoFiles[pathname], import.meta.url)));
      res.writeHead(200, { "Content-Type": type(pathname) }).end(bytes);
      return;
    }
    const image = pathname.slice("/img/".length);
    if (pathname.startsWith("/img/") && sampleImages.has(image)) {
      const bytes = await readFile(new URL(`../../docs/img/${image}`, import.meta.url));
      res.writeHead(200, { "Content-Type": type(image) }).end(bytes);
      return;
    }
    const upstream = await fetch(hub + pathname);
    res.writeHead(upstream.status, { "Content-Type": upstream.headers.get("content-type") || "application/octet-stream" });
    res.end(Buffer.from(await upstream.arrayBuffer()));
  } catch (error) {
    console.error(error.message);
    if (!res.headersSent) res.writeHead(502, { "Content-Type": "text/plain; charset=utf-8" });
    res.end("Collie preview is warming up");
  }
}).listen(portNumber(values.port), "127.0.0.1");
