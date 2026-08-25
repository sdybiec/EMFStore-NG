/**
 * Shared real-browser + live-server scaffolding for the ADR 0015 phase-2 browser exercises. It factors out what every
 * live-browser harness needs — building the browser assets (the J2CL bundle is a Maven prerequisite; the worker + the
 * page entry modules are esbuilt here to classic IIFE), launching the *real* Vellum server on a loopback port, and
 * serving the assets while reverse-proxying the API from a single origin (so the browser is same-origin, no CORS) — and
 * hands a driver a ready `{ browser, origin, serverUrl, bundleNames }`. Both the single-actor `run-live-loop.mjs` and the
 * multi-actor Tier-WB `run-wb.mjs` build on it, so the "stand up Chromium over real OPFS/IndexedDB against a live server"
 * logic lives in one place.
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

export const SKIP = 2;

/** Exits with the SKIP code (not a failure) if a build prerequisite is missing, printing how to produce it. */
export function requirePrereqs() {
  const need = (path, hint) => {
    if (!existsSync(path)) {
      console.log(`SKIP: missing ${path}\n      build it: ${hint}`);
      process.exit(SKIP);
    }
  };
  need(join(SERVER_DIST, "lib"), "mvn -pl repository-dist -am package");
  need(BUNDLE_DIR, "mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package");
  try {
    execSync("java -version", { stdio: "ignore" });
  } catch {
    console.log("SKIP: no `java` on PATH");
    process.exit(SKIP);
  }
}

export const freePort = () =>
  new Promise((res, rej) => {
    const s = net.createServer();
    s.listen(0, "127.0.0.1", () => {
      const p = s.address().port;
      s.close(() => res(p));
    });
    s.on("error", rej);
  });
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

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

function rank(f) {
  return f.includes("bootstrap") ? 0 : f.includes("-jre-") ? 1 : 2;
}

/**
 * Builds the browser assets and returns the served-file map + the goog bundle script names. `pages` is a list of
 * `{ path, entry }` — each esbuilt (IIFE, browser) and served at `path`; the first page is also served at `/` inside a
 * minimal HTML shell. The worker is always built and served at `/worker.bundle.js`.
 */
export async function buildAssets({ pages }) {
  console.log("building client dist + browser bundles…");
  execSync("npx tsc -p tsconfig.json", { cwd: CLIENT, stdio: "inherit" });
  const bundleOne = async (entry) =>
    (await build({ entryPoints: [entry], bundle: true, format: "iife", platform: "browser", write: false })).outputFiles[0].text;

  const bundleNames = ["/bootstrap.bundle.js", "/jre.bundle.js", "/app.bundle.js"];
  const files = new Map();
  readdirSync(BUNDLE_DIR)
    .filter((f) => f.endsWith(".bundle.js"))
    .sort((a, b) => rank(a) - rank(b))
    .forEach((f, i) => files.set(bundleNames[i], readFileSync(join(BUNDLE_DIR, f))));
  files.set("/worker.bundle.js", Buffer.from(await bundleOne(join(CLIENT, "src/runtime/mergecore.worker.ts"))));
  for (const p of pages) files.set(p.path, Buffer.from(await bundleOne(p.entry)));
  files.set("/", Buffer.from(`<!doctype html><meta charset=utf-8><title>vellum harness</title><script src="${pages[0].path}"></script>`));
  return { files, bundleNames };
}

/**
 * Launches the real Vellum server on a free loopback port; returns its url + a killer + a log-tail accessor.
 * `extraEnv` merges additional `VELLUM_*` env (e.g. `VELLUM_UI_DIR` to have the server serve a built SPA at `/`).
 */
export async function startServer(extraEnv = {}) {
  const serverPort = await freePort();
  const serverUrl = `http://127.0.0.1:${serverPort}`;
  const server = spawn(
    "java",
    ["-cp", join(SERVER_DIST, "lib", "*"), "com.humanfactor.emf.repository.launch.ServerLauncher"],
    { env: { ...process.env, VELLUM_REPOSITORY_PORT: String(serverPort), VELLUM_USERS: "e2e:e2epass", ...extraEnv }, stdio: ["ignore", "pipe", "pipe"] },
  );
  let log = "";
  server.stdout.on("data", (d) => (log += d));
  server.stderr.on("data", (d) => (log += d));
  for (let i = 0; ; i++) {
    try {
      await fetch(serverUrl + "/projects");
      break;
    } catch {
      if (i >= 60) {
        server.kill("SIGKILL");
        throw new Error("server never came up:\n" + log.slice(-1500));
      }
      await sleep(500);
    }
  }
  return { serverUrl, kill: () => server.kill("SIGKILL"), logTail: () => log.slice(-1500) };
}

/** Serves `files` and reverse-proxies everything else to `serverUrl` from a single origin; returns the origin + close. */
export async function startProxy({ files, serverUrl }) {
  const proxy = http.createServer((req, res) => {
    const path = req.url.split("?")[0];
    if (req.method === "GET" && files.has(path)) {
      res.setHeader("content-type", path.endsWith(".js") ? "text/javascript" : "text/html");
      res.end(files.get(path));
      return;
    }
    const up = http.request(serverUrl + req.url, { method: req.method, headers: { ...req.headers, host: serverUrl.replace(/^https?:\/\//, "") } }, (ur) => {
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
  return { origin: `http://127.0.0.1:${proxyPort}`, close: () => proxy.close() };
}

/**
 * The whole lifecycle: check prereqs, build assets, launch the server, serve a single origin, launch Chromium, run
 * `drive({ browser, origin, serverUrl, bundleNames })`, and tear everything down. Returns the driver's result.
 */
export async function runHarness({ pages, drive }) {
  requirePrereqs();
  const { files, bundleNames } = await buildAssets({ pages });
  const server = await startServer();
  const proxy = await startProxy({ files, serverUrl: server.serverUrl });
  console.log(`origin ${proxy.origin}  → server ${server.serverUrl}\nserver ready`);
  const shell = resolveHeadlessShell();
  const launch = () => chromium.launch({ executablePath: shell, args: ["--no-sandbox"] });
  const browser = await launch();
  // Additional independent browser PROCESSES (Tier WC): each is its own Chromium with its own storage + event loop, so
  // actors in different browsers share nothing but the live server. Tracked here for teardown.
  const extraBrowsers = [];
  const launchBrowser = async () => {
    const b = await launch();
    extraBrowsers.push(b);
    return b;
  };
  try {
    return await drive({ browser, launchBrowser, origin: proxy.origin, serverUrl: server.serverUrl, bundleNames });
  } catch (e) {
    console.error("harness error:", e.message, "\nserver tail:\n" + server.logTail());
    throw e;
  } finally {
    for (const b of extraBrowsers) await b.close().catch(() => {});
    await browser.close();
    proxy.close();
    server.kill();
  }
}
