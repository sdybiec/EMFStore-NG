// Does a browser actually get to read the headers the server advertises? Only a browser can say: the expose
// list is a string the server sends, and its whole effect is a rule Chromium applies to `headers.get`.
//
// WHY THIS TIER EXISTS SEPARATELY. Every other browser tier runs same-origin on purpose — the harness proxy
// serves the page and reverse-proxies the API, so CORS never engages and the browser can read everything. That
// makes them structurally unable to see this, which is how `Access-Control-Expose-Headers` came to list
// `X-Correlation-Id` for months while no server set one, and how the three `X-Vellum-Residency-*` headers were
// added to that list with nothing checking a browser could read them.
//
// WHAT THIS DOES NOT SHOW, measured rather than assumed. It does not read a 451's residency headers, because a
// 451 needs a project the caller may READ and `SecuredRepositoryService.guard` authorizes *before* it checks
// residency: on a node pinned away from the default tenant, a never-shared project answers **403**, and the
// share that would create it is itself a project-scoped call the same pin refuses. One server start cannot
// produce a readable project owned by a pinned tenant. So the division of labour is: this tier proves the
// browser honours the list, and `RepositoryHttpServerCorsTest` proves the three residency names are in it.
import { runHarness } from "./harness.mjs";
import { assertDeclaredCount } from "../declared-count.mjs";

const r = await runHarness({
  pages: [{ path: "/main.bundle.js", entry: new URL("./cors-exposure.browser.ts", import.meta.url).pathname }],
  async drive({ browser, origin, serverUrl, adminUrl }) {
    const ctx = await browser.newContext();
    const page = await ctx.newPage();
    page.on("pageerror", (e) => console.log("[pageerror]", e.message));
    await page.goto(origin + "/");
    const fromBrowser = await page.evaluate(([s, a]) => window.corsProbe(s, a), [serverUrl, adminUrl]);
    await ctx.close();

    // The same request from Node, carrying the same Origin and bound by no CORS rule. This is what makes the
    // browser's nulls mean "hidden" rather than "never sent" — without it, a server that stopped emitting
    // `Vary` entirely would satisfy the control below.
    const direct = await fetch(serverUrl + "/metrics", { headers: { Origin: origin } });
    const adminDirect = await fetch(adminUrl + "/admin/node", { headers: { Origin: origin } });
    return {
      origin,
      fromBrowser,
      adminOnTheWire: {
        status: adminDirect.status,
        vary: adminDirect.headers.get("Vary"),
        correlationId: adminDirect.headers.get("X-Correlation-Id"),
        allowOrigin: adminDirect.headers.get("Access-Control-Allow-Origin"),
        exposeList: adminDirect.headers.get("Access-Control-Expose-Headers"),
      },
      onTheWire: {
        status: direct.status,
        vary: direct.headers.get("Vary"),
        correlationId: direct.headers.get("X-Correlation-Id"),
        allowOrigin: direct.headers.get("Access-Control-Allow-Origin"),
        exposeList: direct.headers.get("Access-Control-Expose-Headers"),
      },
    };
  },
});

const b = r.fromBrowser ?? {};
const w = r.onTheWire ?? {};
const a = b.admin ?? {};
const aw = r.adminOnTheWire ?? {};
/**
 * Whether an `Access-Control-Expose-Headers` value names `header` as one of its entries. These checks used
 * `list.includes(header)`, a substring search: "X-Correlation-Id" passed against a list naming only
 * "X-Correlation-Id-Extra". The comparison stays case-sensitive, as it was, so this accepts only what the substring
 * search accepted.
 */
const exposes = (list, header) => (list ?? "").split(",").some((entry) => entry.trim() === header);
const checks = [
  // The cross-origin GET happened at all: the preflight was answered and the Origin allow-listed.
  ["a cross-origin GET with a custom header completes", b.status === 200],
  ["the response body crossed, not just the status line", (b.bodyStart ?? "").length > 0],
  ["a CORS-safelisted header is readable", (b.contentType ?? "").length > 0],
  // The claim.
  ["an exposed header is readable from the browser", b.correlationId === "cors-probe-id"],
  // The control for the claim.
  // `=== null` AND a real response: a refused request also reports a null header, so without the status this
  // control passes hardest exactly when nothing was fetched. Found by injection -- it passed while five of its
  // neighbours failed because the preflight had been refused.
  ["a header the server sends and does not expose is hidden from the browser", b.vary === null && b.status === 200],
  // The controls for the control: the hidden header really was on the wire, and the grant really was given.
  ["that hidden header is present on the wire to a non-browser caller", w.vary === "Origin"],
  ["the exposed header is on the wire too", w.correlationId === "cors-probe-id" || (w.correlationId ?? "").length > 8],
  // Was a tautology in the first draft (`w.allowOrigin === w.allowOrigin` whenever an env var was unset),
  // which is a check that cannot fail. The origin is carried out of the driver and compared to it instead.
  ["the server echoed this exact origin rather than a wildcard", w.allowOrigin === r.origin && !!r.origin],
  ["the expose list names the residency trio the server sends on a 451",
    ["X-Vellum-Residency-Tenant", "X-Vellum-Residency-Pinned-Region", "X-Vellum-Residency-Node-Region"]
      .every((h) => exposes(w.exposeList, h))],

  // The operator port, a third origin. Until the launcher handed it the allowlist it granted none, so every
  // line below was unreachable on a launched node while two tests covered it -- one checking the parse, one
  // constructing the server and calling the setter itself.
  // 0 is the driver's report of a refused preflight: the browser rejects the fetch outright when the allowlist
  // does not name this origin, and the driver turns that into a status rather than letting it crash the tier.
  // The failure dump below carries the browser's own message in `blocked`.
  ["the admin port answers a cross-origin GET from the browser", a.status === 200 || a.status === 401],
  ["the correlation id it echoes is readable from the browser", a.correlationId === "cors-probe-admin"],
  ["a header it sends and does not expose is hidden from the browser",
    a.vary === null && (a.status === 200 || a.status === 401)],
  ["the admin port granted this origin on the wire", aw.allowOrigin === r.origin && !!r.origin],
  ["its expose list names the one header it sends", exposes(aw.exposeList, "X-Correlation-Id")],
  ["that hidden header is present on the wire to a non-browser caller", aw.vary === "Origin"],
];

console.log("\n=== assertions ===");
// A floor, not a count: adding checks never trips it, losing them has to be deliberate. The published count
// lives in the verification map and is compared by assertDeclaredCount below — a different claim, as
// declared-count.mjs explains at length.
const MINIMUM = 15;
let code = 0;
if (checks.length < MINIMUM) {
  console.log(`\nFAILED: only ${checks.length} check(s) were assembled; this exercise has ${MINIMUM}.`);
  code = 1;
}
for (const [n, ok] of checks) { console.log(`${ok ? "PASS" : "FAIL"}  ${n}`); if (!ok) code = 1; }
if (code) console.log(JSON.stringify(r, null, 2).slice(0, 1500));
console.log(code ? "\nFAILED" : `\nCORS exposure: ${checks.length}/${checks.length} checks pass in a real browser ✓`);
assertDeclaredCount(checks.length);
process.exit(code);
