/**
 * The real-browser + live-server exercise for the offline-first client loop (ADR 0015 phase 2 — the one thing the Node
 * harnesses cannot verify). It:
 *   1. builds the browser assets — the J2CL bundle is a prerequisite (Maven), the worker + test module are esbuilt here;
 *   2. launches the *real* Vellum server (the standalone dist) on a loopback port;
 *   3. serves the assets and reverse-proxies the API from a single origin (so the browser is same-origin, no CORS);
 *   4. drives real Chromium through `live-loop.browser.ts`: login + share, then a transpiled `WorkspaceHost` in a real
 *      Web Worker over the real OPFS pending log + IndexedDB snapshot store + `fetch` transport — open → record →
 *      commit (to the live server) → update, then a worker restart to prove crash recovery;
 *   5. asserts the results.
 *
 *   node vellum-client-web/e2e/run-live-loop.mjs
 *
 * Prerequisites (skips with a clear message if absent — not a failure): a JDK on PATH; the standalone server dist
 * (`mvn -pl repository-dist -am package`); the transpiled merge-core bundle
 * (`mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package`); and Playwright's Chromium.
 */
import { chromium } from "playwright";
import { build } from "esbuild";
import http from "node:http";
import net from "node:net";
import { spawn, execSync } from "node:child_process";
import { readFileSync, readdirSync, existsSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLIENT = resolve(HERE, "..");
const REPO = resolve(CLIENT, "..");
const SERVER_DIST = join(REPO, "repository-dist/target/vellum-server");
const BUNDLE_DIR = join(REPO, "vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT");

const SKIP = 2;
function need(path, hint) {
  if (!existsSync(path)) {
    console.log(`SKIP: missing ${path}\n      build it: ${hint}`);
    process.exit(SKIP);
  }
}
need(join(SERVER_DIST, "lib"), "mvn -pl repository-dist -am package");
need(BUNDLE_DIR, "mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package");
try {
  execSync("java -version", { stdio: "ignore" });
} catch {
  console.log("SKIP: no `java` on PATH");
  process.exit(SKIP);
}

const freePort = () =>
  new Promise((res, rej) => {
    const s = net.createServer();
    s.listen(0, "127.0.0.1", () => {
      const p = s.address().port;
      s.close(() => res(p));
    });
    s.on("error", rej);
  });
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// 1. Build the browser assets. The client dist must exist (live-loop.browser.ts imports it); build it, then esbuild
//    the worker + test module to classic IIFE (the worker importScripts()es the goog bundles, so it must be classic).
console.log("building client dist + browser bundles…");
execSync("npx tsc -p tsconfig.json", { cwd: CLIENT, stdio: "inherit" });
const workerBundle = (
  await build({
    entryPoints: [join(CLIENT, "src/runtime/mergecore.worker.ts")],
    bundle: true,
    format: "iife",
    platform: "browser",
    write: false,
  })
).outputFiles[0].text;
const mainBundle = (
  await build({
    entryPoints: [join(HERE, "live-loop.browser.ts")],
    bundle: true,
    format: "iife",
    platform: "browser",
    write: false,
  })
).outputFiles[0].text;

// 2. Launch the real Vellum server.
const serverPort = await freePort();
const serverUrl = `http://127.0.0.1:${serverPort}`;
const server = spawn(
  "java",
  ["-cp", join(SERVER_DIST, "lib", "*"), "com.humanfactor.emf.repository.launch.ServerLauncher"],
  { env: { ...process.env, VELLUM_REPOSITORY_PORT: String(serverPort), VELLUM_USERS: "e2e:e2epass" }, stdio: ["ignore", "pipe", "pipe"] },
);
let serverLog = "";
server.stdout.on("data", (d) => (serverLog += d));
server.stderr.on("data", (d) => (serverLog += d));

// 3. Single origin: static assets + reverse-proxy of the API → the browser is same-origin (no CORS).
function rank(f) {
  return f.includes("bootstrap") ? 0 : f.includes("-jre-") ? 1 : 2;
}
const bundleNames = ["/bootstrap.bundle.js", "/jre.bundle.js", "/app.bundle.js"];
const files = new Map();
readdirSync(BUNDLE_DIR)
  .filter((f) => f.endsWith(".bundle.js"))
  .sort((a, b) => rank(a) - rank(b))
  .forEach((f, i) => files.set(bundleNames[i], readFileSync(join(BUNDLE_DIR, f))));
files.set("/worker.bundle.js", Buffer.from(workerBundle));
files.set("/main.bundle.js", Buffer.from(mainBundle));
files.set("/", Buffer.from(`<!doctype html><meta charset=utf-8><title>vellum live loop</title><script src="/main.bundle.js"></script>`));

const proxy = http.createServer((req, res) => {
  const path = req.url.split("?")[0];
  if (req.method === "GET" && files.has(path)) {
    res.setHeader("content-type", path.endsWith(".js") ? "text/javascript" : "text/html");
    res.end(files.get(path));
    return;
  }
  const up = http.request(serverUrl + req.url, { method: req.method, headers: { ...req.headers, host: `127.0.0.1:${serverPort}` } }, (ur) => {
    res.writeHead(ur.statusCode ?? 502, ur.headers);
    ur.pipe(res);
  });
  up.on("error", () => {
    res.statusCode = 502;
    res.end("proxy error");
  });
  req.pipe(up);
});
const proxyPort = await freePort();
await new Promise((r) => proxy.listen(proxyPort, "127.0.0.1", r));
const origin = `http://127.0.0.1:${proxyPort}`;
console.log(`origin ${origin}  → server ${serverUrl}`);

for (let i = 0; ; i++) {
  try {
    await fetch(serverUrl + "/projects");
    break;
  } catch {
    if (i >= 60) {
      console.error("server never came up:\n" + serverLog.slice(-1500));
      server.kill("SIGKILL");
      process.exit(1);
    }
    await sleep(500);
  }
}
console.log("server ready");

// 4. Drive the browser.
let exitCode = 0;
const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
try {
  const page = await browser.newPage();
  page.on("console", (m) => console.log("[page]", m.text()));
  page.on("pageerror", (e) => console.log("[pageerror]", e.message));
  await page.goto(origin + "/");
  const result = await page.evaluate((cfg) => window.liveLoop(cfg), {
    serverUrl: origin,
    username: "e2e",
    password: "e2epass",
    projectId: "e2e-proj",
    branch: "trunk",
    workerUrl: "/worker.bundle.js",
    bundleScripts: bundleNames,
  });

  const eq = (a, b) => JSON.stringify(a) === JSON.stringify(b);
  const checks = [
    ["share (RepositoryEndpoint) created the project on the live server", typeof result.baseVersion === "string" && result.baseVersion.length > 0],
    ["checkout materialized the shared base version from the server", result.checkoutVersion === result.baseVersion],
    ["checkout returned the server's state (title=orig)", JSON.stringify(result.checkoutProject).includes("orig")],
    ["commit accepted by the live server (COMMITTED)", result.commit?.status === "COMMITTED"],
    ["commit advanced the base version", result.commit?.version && result.commit.version !== result.baseVersion],
    ["server head == the committed version", result.head?.version === result.commit?.version],
    ["update is UP_TO_DATE after commit", result.update?.status === "UP_TO_DATE"],
    ["checkout-recover preserved the uncommitted edit across the restart", eq(result.pendingAfter, result.pendingBefore) && Array.isArray(result.pendingAfter) && result.pendingAfter.length === 1],
    ["recovered base == the committed version", result.baseAfter === result.commit?.version],
    ["recovered working state has the uncommitted edit", JSON.stringify(result.projectAfter).includes("uncommitted")],
    ["forced NDJSON streaming commit (POST /commit-stream) accepted by the live server", typeof result.streamCommit?.version === "string" && result.streamCommit.version.length > 0 && result.streamCommit.version !== result.head?.version],
    ["streaming commit advanced the live server head", result.headAfterStream?.version === result.streamCommit?.version],
  ];
  console.log("\n=== assertions ===");
  for (const [name, ok] of checks) {
    console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
    if (!ok) exitCode = 1;
  }
  if (exitCode !== 0) console.log("\nresult:\n" + JSON.stringify(result, null, 2).slice(0, 2000));
  console.log(
    exitCode === 0
      ? "\nreal-browser live-server exercise: 12/12 checks pass — the transpiled engine ran in Chromium over real\n" +
          "OPFS + IndexedDB, shared + checked out from the live Vellum server, committed to it (buffered), recovered its\n" +
          "uncommitted work across a restart (checkout-recover, no clobber), and streamed an NDJSON commit the live\n" +
          "server accepted ✓"
      : "\nFAILED",
  );
} catch (e) {
  console.error("harness error:", e.message, "\nserver tail:\n" + serverLog.slice(-1200));
  exitCode = 1;
} finally {
  await browser.close();
  proxy.close();
  server.kill("SIGKILL");
}
process.exit(exitCode);

/** Prefer Playwright's `chromium_headless_shell` (this Chromium build removed the old `--headless` mode). */
function resolveHeadlessShell() {
  const root = process.env.PLAYWRIGHT_BROWSERS_PATH;
  if (root && existsSync(root)) {
    const shell = readdirSync(root).find((d) => d.startsWith("chromium_headless_shell"));
    if (shell) {
      const bin = join(root, shell, "chrome-linux", "headless_shell");
      if (existsSync(bin)) return bin;
    }
  }
  return chromium.executablePath();
}
