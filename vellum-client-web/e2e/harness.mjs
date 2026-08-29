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
import { readFileSync, readdirSync, existsSync, statSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const CLIENT = resolve(HERE, "..");
const REPO = resolve(CLIENT, "..");
const SERVER_DIST = join(REPO, "repository-dist/target/vellum-server");
const BUNDLE_DIR = join(REPO, "vellum-engine-mergecore/target/vellum-engine-mergecore-0.1.0-SNAPSHOT");

export const SKIP = 2;

/** The newest mtime (ms) under `dir`, recursively, or 0 when it does not exist. */
function newestUnder(dir) {
  if (!existsSync(dir)) return { at: 0, path: null };
  let newest = { at: 0, path: null };
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const child = join(dir, entry.name);
    const found = entry.isDirectory() ? newestUnder(child) : { at: statSync(child).mtimeMs, path: child };
    if (found.at > newest.at) newest = found;
  }
  return newest;
}

/** The newest mtime among several files/directories, whichever exists. */
function newestOf(paths) {
  let newest = { at: 0, path: null };
  for (const p of paths) {
    if (!existsSync(p)) continue;
    const found = statSync(p).isDirectory() ? newestUnder(p) : { at: statSync(p).mtimeMs, path: p };
    if (found.at > newest.at) newest = found;
  }
  return newest;
}

/**
 * The prebuilt artifacts these harnesses run against, and the sources each is built from.
 *
 * The server dist's inputs are derived from the jars the dist actually contains rather than a hand-kept list: a
 * `<module>-<version>.jar` in `lib/` that matches a sibling module directory contributes that module's `src/main`.
 * If the dist starts packaging another module, this notices without being edited.
 *
 * The engine bundle's inputs are the three source roots `vellum-engine-mergecore/pom.xml` names (`core.src`,
 * `client.src`, and its own `src/main/java`), plus the pom itself, whose antrun `replace` rules rewrite the copied
 * sources and so change the transpiler's input without any source file changing.
 */
function staleArtifacts() {
  const stale = [];

  const libDir = join(SERVER_DIST, "lib");
  const distInputs = readdirSync(libDir)
    .filter((jar) => jar.endsWith(".jar"))
    .map((jar) => join(REPO, jar.replace(/-\d[^-]*(-SNAPSHOT)?\.jar$/, ""), "src/main"))
    .filter((src) => existsSync(src));
  const distBuiltAt = newestUnder(libDir).at;
  const distSource = newestOf(distInputs);
  if (distSource.at > distBuiltAt) {
    stale.push({ what: "the server dist", source: distSource.path, hint: "mvn -pl repository-dist -am package -DskipTests" });
  }

  const engineSource = newestOf([
    join(REPO, "repository-core/src/main/java"),
    join(REPO, "repository-client/src/main/java"),
    join(REPO, "vellum-engine-mergecore/src/main/java"),
    join(REPO, "vellum-engine-mergecore/pom.xml"),
  ]);
  if (engineSource.at > newestUnder(BUNDLE_DIR).at) {
    stale.push({
      what: "the transpiled engine bundle",
      source: engineSource.path,
      hint: "mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore clean package -DskipTests",
    });
  }
  return stale;
}

/**
 * Exits with the SKIP code (not a failure) if a build prerequisite is missing, printing how to produce it — and
 * **fails** if one is present but older than the sources it was built from.
 *
 * Missing and stale are different problems and get different exits on purpose. A missing artifact means this tree
 * cannot run the exercise, which is a fine reason to skip. A stale one means it *will* run, against something that
 * is not the code under test, and report a result that looks real: a browser calling a route the running server was
 * built before gets `no route: POST …`, which reads as a client bug. That cost a real debugging detour, so it is a
 * hard failure naming the artifact, the source file that outdates it, and the command that fixes it.
 *
 * `VELLUM_E2E_SKIP_FRESHNESS=1` downgrades it to a warning, for the case where you are deliberately testing an old
 * server against a new client.
 */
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

  const stale = staleArtifacts();
  if (stale.length > 0) {
    const lenient = process.env.VELLUM_E2E_SKIP_FRESHNESS === "1";
    for (const { what, source, hint } of stale) {
      console.log(
        `${lenient ? "WARN" : "STALE"}: ${what} is older than its sources\n` +
          `       newer: ${source.replace(REPO + "/", "")}\n` +
          `       rebuild: ${hint}`,
      );
    }
    if (!lenient) {
      console.log("\n(set VELLUM_E2E_SKIP_FRESHNESS=1 to run anyway — results will not reflect your working tree)");
      process.exit(1);
    }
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
