/**
 * A real-browser + live-server exercise for the **example apps' offline editor** (ADR 0015 phase 4), run against each of
 * the React, Svelte and Vue apps (`spa-apps.mjs`). Where `run-live-loop.mjs` drives the engine directly, this drives
 * each app's actual UI in real Chromium: it
 * builds the SPA (`vite build`, which stages the transpiled engine bundles into `dist/engine/`), serves the built app
 * from a single origin that reverse-proxies the API to a live Vellum server, seeds a Rubric project, then clicks through
 * the app — log in, open the project, edit a string attribute, and commit — and asserts the **live server head
 * advanced with the edited value**. This proves the whole SPA wiring end to end: the Vite engine-bundle plugin, the
 * classic engine Web Worker, `useEngineWorkspace` / `useWorkspace`, and the commit-first `commitWithRebase` push.
 *
 *   node vellum-client-web/e2e/run-spa-live.mjs
 *
 * Prerequisites (skips with a clear message, exit 0, if absent): a JDK; the standalone server dist
 * (`mvn -pl repository-dist -am package`); the transpiled engine bundle
 * (`mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package`); Playwright's Chromium; and the SPA's installed
 * node_modules (`npm --prefix vellum-example-spa install`).
 */
import { readdirSync, readFileSync, statSync } from "node:fs";
import http from "node:http";
import { extname, join, posix, relative } from "node:path";
import { chromium } from "playwright";
import { resolveHeadlessShell, startServer } from "./harness.mjs";
import { forEachApp, prepareApps } from "./spa-apps.mjs";
import { VellumClient } from "../dist/index.js";
import { assertDeclaredCount } from "../declared-count.mjs";

// --- prerequisites, and build each app (stages dist/engine/ via the vellum-engine Vite plugin) ----
// This tier has always FAILED (not skipped) on a build with no engine bundles: the engine was not staged.
const apps = prepareApps({ noEngine: "fail" });

// --- load the built SPA into a path→file map -----------------------------------------------------
const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".json": "application/json; charset=utf-8",
  ".svg": "image/svg+xml",
  ".ico": "image/x-icon",
  ".map": "application/json; charset=utf-8",
};
/** One app's built files, as a path → file map. */
function filesOf(dist) {
  const files = new Map();
  (function walk(dir) {
    for (const name of readdirSync(dir)) {
      const abs = join(dir, name);
      if (statSync(abs).isDirectory()) {
        walk(abs);
      } else {
        const url = "/" + posix.normalize(relative(dist, abs).split(/[\\/]/).join("/"));
        files.set(url, { buf: readFileSync(abs), type: MIME[extname(abs)] ?? "application/octet-stream" });
      }
    }
  })(dist);
  return files;
}

const freePort = () =>
  new Promise((res, rej) => {
    const s = http.createServer();
    s.listen(0, "127.0.0.1", () => {
      const p = s.address().port;
      s.close(() => res(p));
    });
    s.on("error", rej);
  });

/** Serves the built SPA and reverse-proxies everything else to the live server; `/sw.js` is 404'd to keep the read-cache
 *  service worker out of the way. Returns the single origin + a close(). */
async function serveSpa(serverUrl, files) {
  const server = http.createServer((req, res) => {
    const path = req.url.split("?")[0];
    if (req.method === "GET" && path === "/sw.js") {
      res.statusCode = 404;
      res.end("no service worker under test");
      return;
    }
    const file = req.method === "GET" && files.get(path === "/" ? "/index.html" : path);
    if (file) {
      res.setHeader("content-type", file.type);
      res.end(file.buf);
      return;
    }
    const up = http.request(
      serverUrl + req.url,
      { method: req.method, headers: { ...req.headers, host: serverUrl.replace(/^https?:\/\//, "") } },
      (ur) => {
        res.writeHead(ur.statusCode ?? 502, ur.headers);
        ur.pipe(res);
      },
    );
    up.on("error", () => {
      res.statusCode = 502;
      res.end("proxy error");
    });
    req.pipe(up);
  });
  const port = await freePort();
  await new Promise((r) => server.listen(port, "127.0.0.1", r));
  return { origin: `http://127.0.0.1:${port}`, close: () => server.close() };
}

// --- the model we seed: a Book with a string `title` attribute (the SPA edits string attributes) --
const BASE = {
  elements: [
    {
      id: "book",
      type: "Book",
      attributes: { title: { k: "s", v: "orig" } },
      references: {},
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ],
};
const PROJECT = "spa-e2e";
// The server always creates a shared project's first branch as its default (`Branch.DEFAULT` = "trunk"), which is what
// the SPA's read APIs and this runner's head/checkout assertions resolve against.
const BRANCH = "trunk";

/** One app's scenario: a fresh server, the app served from one origin that proxies the API, edit → commit. */
async function runApp(browser, app) {
  const server = await startServer();
  const seed = VellumClient.open(server.serverUrl);
  await seed.login("e2e", "e2epass");
  const shared = await seed.endpoint.share(PROJECT, BASE, { author: "e2e", timestamp: null, message: "init" });
  const proxy = await serveSpa(server.serverUrl, filesOf(app.dist));
  console.log(`[${app.label}] origin ${proxy.origin}  → server ${server.serverUrl}; seeded ${PROJECT}@${shared.version}`);
  const result = {};
  const context = await browser.newContext(); // isolated storage per app
  try {
    const page = await context.newPage();
    page.on("console", (m) => console.log(`[${app.label} page]`, m.text()));
    page.on("pageerror", (e) => console.log(`[${app.label} pageerror]`, e.message));
    await page.goto(proxy.origin + "/");

    // 1. Log in against the (proxied) live server.
    await page.getByLabel("Server").fill(proxy.origin);
    await page.getByLabel("Username").fill("e2e");
    await page.getByLabel("Password").fill("e2epass");
    await page.getByRole("button", { name: "Connect" }).click();

    // 2. Open the seeded project — its detail view + the offline editor mount.
    await page.getByRole("button", { name: PROJECT }).first().click({ timeout: 15000 });

    // 3. Wait for the offline engine to open (worker boot + importScripts of the ~4MB JRE bundle) and read the base.
    //    On a timeout, dump the detail panel's text so a CI failure shows the editor's state (opening / unavailable / …).
    try {
      await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });
    } catch (e) {
      console.log(`[${app.label} detail panel]\n` + (await page.locator(".detail").innerText().catch(() => "(no .detail)")));
      throw e;
    }

    // 4. Edit the string attribute and record it into the pending log.
    const input = page.getByLabel("New value");
    await input.waitFor({ timeout: 15000 });
    await input.fill("edited-by-spa");
    await page.getByRole("button", { name: /record edit/i }).click();
    await page.getByText(/\d+ pending/).waitFor({ timeout: 15000 });

    // 5. Commit with the commit-first rebase loop; pending clears on success.
    await page.getByRole("button", { name: /commit \(rebase\)/i }).click();
    await page.getByText(/\d+ pending/).waitFor({ state: "detached", timeout: 30000 });

    // 6. Assert against the LIVE server: the head advanced past the seeded version, carrying the edited value.
    const head = await seed.endpoint.headOf(PROJECT, BRANCH);
    const checkout = await seed.endpoint.checkout(PROJECT, BRANCH);
    result.sharedVersion = shared.version;
    result.head = head;
    result.title = ((checkout.project?.elements ?? []).find((e) => e.id === "book")?.attributes?.title ?? {}).v;
  } finally {
    await context.close();
    proxy.close();
    server.kill();
  }
  return result;
}

const browser = await chromium.launch({ executablePath: resolveHeadlessShell(), args: ["--no-sandbox"] });
let results;
try {
  results = await forEachApp(apps, (app) => runApp(browser, app));
} finally {
  await browser.close();
}

const checks = apps.flatMap(({ label }) => {
  const result = results[label] ?? {};
  return [
    [`${label}: the live server head advanced past the seeded version`, !!result.head && result.head !== result.sharedVersion],
    [`${label}: the committed head carries the app's edited value`, result.title === "edited-by-spa"],
  ];
});
console.log("\n=== assertions ===");
// A count nobody reads is not a check. Proven necessary: truncating this list to a single entry left this
// runner printing `1/1 checks pass` and exiting 0, with the success text below still claiming everything the
// exercise covers. MINIMUM is the count this exercise had when the floor was written — adding checks never
// trips it, losing them does. Raise it deliberately; never lower it to match a loss.
const MINIMUM = 6; // 2 per app; raised from 2 when the Svelte and Vue apps joined
let exitCode = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has 6. A shorter list\n` + "reports a shorter green, which is indistinguishable from a pass to anything reading the exit code.");
  exitCode = 1;
}
for (const [name, ok] of checks) {
  console.log(`${ok ? "PASS" : "FAIL"}  ${name}`);
  if (!ok) exitCode = 1;
}
if (exitCode !== 0) console.log("\nresults:\n" + JSON.stringify(results, null, 2));
console.log(
  exitCode === 0
    ? `\nexample-SPA offline-editor exercise: ${checks.length}/${checks.length} checks pass — each of the React, Svelte and\n` +
        "Vue example apps ran built in Chromium, opened the J2CL engine in a Web Worker (bundles served by the Vite plugin),\n" +
        "and drove a real edit → commit that advanced the live server head with the edited value ✓"
    : "\nFAILED",
);
// The map publishes this tier's count; this is where the number that was published gets compared with the
// number that ran. The floor above is a different claim -- it catches checks vanishing, never the document
// overstating them, and those two failures look nothing alike.
assertDeclaredCount(checks.length);
process.exit(exitCode);
