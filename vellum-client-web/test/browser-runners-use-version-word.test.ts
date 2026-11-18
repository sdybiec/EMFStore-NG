import { describe, expect, it } from "vitest";
import { readdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * **The browser runners match runtime text only through `versionWord`.**
 *
 * `version-word.test.ts` proves the helper bounds a version. It cannot prove anyone calls it: a runner that went back
 * to a hand-written match would pass there, and pass in the browser too, because the apps render well-formed headings
 * today. That is how the three SPA runners got here. Each wrote its own match and each left a different side open,
 * and nothing failed until a falsification was aimed at it.
 *
 * <p>A runtime value can reach a text match in three ways, and every hand-written version match in the SPA runners'
 * history was one of them (the fixtures below are those lines, verbatim):
 *
 * <ul>
 *   <li>a pattern built at runtime, `new RegExp("base\\s+" + escapeRegExp(head))`;
 *   <li>a Playwright text locator given a plain string, `getByText(head)`, which is a substring match by default;
 *   <li>a string search for a variable, `bHeadAfter.includes(result.head)`.
 * </ul>
 *
 * <p>So the scan forbids all three outside the helper. A runner's text matches must be a literal (string or regex),
 * or `versionWord(…)` imported from `./spa-apps.mjs`. One widening, found by the first run: a template literal whose
 * every interpolation is a module constant the same file defines as a string literal (`` `Forget ${PROJECT}` ``, with
 * `const PROJECT = "spa-server-ui"`) is literal text spelled in two places, so it is allowed. A constant computed at
 * runtime (`const APPS = prepareApps()`) is not, and neither is any other variable.
 *
 * <p>That is deliberately broader than "version matches": a scan cannot tell a version from any other runtime string,
 * nor a string from an array. Extending it past the SPA runners found exactly that: `run-multi-process.mjs` tested
 * presence membership with `named(view).includes(leaver)`, an exact test on an array of user names that reads, to a
 * scan and to a person, like a substring search. It now says `.some((user) => user === leaver)`, which is the same
 * test with its exactness written where both can see it. A runner that needs another non-literal match is a reason
 * to widen the helper or this rule on purpose, not to slip past it.
 *
 * <p>The scanned files are derived: every browser runner in `e2e/`, meaning each `run-*.mjs` and each
 * `*.browser.ts` page a runner bundles into Chromium. So a new runner of either kind is covered on arrival. The
 * modules the runners share are not runners and are not scanned: `harness.mjs` (whose one hit is a directory-name
 * prefix), `model-oracle.mjs`, and `spa-apps.mjs`, which defines the helper. `versionWord` lives in `spa-apps.mjs`
 * because only the SPA runners need it today. A page cannot import that module, since it imports Node built-ins, so
 * a page that needs the helper means moving it somewhere browser-safe first.
 */
const E2E = join(dirname(fileURLToPath(import.meta.url)), "..", "e2e");

/** The source's code, line for line: comments blanked, so prose about a pattern is not mistaken for one. */
function codeLines(source: string): string[] {
  let inBlock = false;
  return source.split("\n").map((raw) => {
    let line = raw;
    if (inBlock) {
      const end = line.indexOf("*/");
      if (end < 0) return "";
      inBlock = false;
      line = line.slice(end + 2);
    }
    const trimmed = line.trimStart();
    if (trimmed.startsWith("//")) return "";
    if (trimmed.startsWith("/*")) {
      const end = trimmed.indexOf("*/", 2);
      if (end < 0) {
        inBlock = true;
        return "";
      }
      line = trimmed.slice(end + 2);
    }
    return line.replace(/\s\/\/\s.*$/, ""); // a trailing comment; "http://" has no space before its slashes
  });
}

/** An argument that is a literal: a string without interpolation, a regex, or a number. */
const LITERAL_ARG = /^\s*(?:"(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|`[^`$]*`|\/(?![/*])(?:[^/\\\n]|\\.)+\/[a-z]*|-?\d)/;
const VERSION_WORD_ARG = /^\s*versionWord\s*\(/;
const TEMPLATE_ARG = /^\s*`((?:[^`\\]|\\.)*)`/;

/** The module constants `source` defines as a plain string literal: `const PROJECT = "spa-server-ui";`. */
function stringConstants(source: string): Set<string> {
  const names = new Set<string>();
  for (const m of source.matchAll(/^const ([A-Z][A-Z0-9_]*) = (?:"(?:[^"\\\n]|\\.)*"|'(?:[^'\\\n]|\\.)*'|`[^`$\n]*`);/gm)) {
    names.add(m[1]!);
  }
  return names;
}

/** A literal, or a template literal whose every `${…}` is one of `constants`. */
function isLiteral(rest: string, constants: Set<string>): boolean {
  if (LITERAL_ARG.test(rest)) return true;
  const template = TEMPLATE_ARG.exec(rest);
  if (!template) return false;
  const holes = [...template[1]!.matchAll(/\$\{([^}]*)\}/g)].map((h) => h[1]!.trim());
  return holes.every((name) => constants.has(name));
}

interface Rule {
  what: string;
  find: RegExp;
  /** Whether the text after the match (the argument) is allowed, given the file's string constants. */
  allows: (rest: string, constants: Set<string>) => boolean;
}

const RULES: Rule[] = [
  { what: "builds a pattern at runtime (use versionWord)", find: /\bRegExp\s*\(/g, allows: () => false },
  {
    what: "defines its own versionWord (import it from ./spa-apps.mjs)",
    find: /\b(?:function\s+versionWord\b|(?:const|let|var)\s+versionWord\s*=)/g,
    allows: () => false,
  },
  {
    what: "matches page text by a non-literal (use versionWord)",
    find: /\b(?:getByText|getByLabel|getByPlaceholder|getByTitle|getByAltText)\s*\(|\bhasText\s*:/g,
    allows: (rest, constants) => isLiteral(rest, constants) || VERSION_WORD_ARG.test(rest),
  },
  {
    what: "searches a string for a non-literal (use versionWord(…).test)",
    find: /\.(?:includes|indexOf|lastIndexOf|startsWith|endsWith|search|match|matchAll)\s*\(/g,
    allows: (rest, constants) => isLiteral(rest, constants),
  },
];

/** Every hand-written text match in `source`, as `line N: <what>: <code>`. */
function handWrittenMatches(source: string): string[] {
  const found: string[] = [];
  const constants = stringConstants(source);
  codeLines(source).forEach((line, i) => {
    for (const rule of RULES) {
      for (const m of line.matchAll(rule.find)) {
        if (!rule.allows(line.slice(m.index! + m[0].length), constants)) found.push(`line ${i + 1}: ${rule.what}: ${line.trim()}`);
      }
    }
  });
  return found;
}

/** Every browser runner: the node half (`run-*.mjs`) and the page it drives (`*.browser.ts`). */
const RUNNERS = readdirSync(E2E)
  .filter((f) => /^run-.*\.mjs$/.test(f) || /\.browser\.ts$/.test(f))
  .sort();

describe("the browser runners use versionWord", () => {
  it("finds the browser runners, both halves", () => {
    // A scan over nothing passes. The list is derived, so a rename or a move must not turn this into that: one of
    // each kind is named, so losing either kind fails here rather than shrinking the scan in silence.
    expect(RUNNERS).toContain("run-spa-two-client.mjs");
    expect(RUNNERS).toContain("run-multi-process.mjs");
    expect(RUNNERS).toContain("live-loop.browser.ts");
    expect(RUNNERS).not.toContain("harness.mjs");
  });

  it("flags every hand-written version match the runners once had", () => {
    // Verbatim from the runners' history (run-spa-two-client before e2e4a2f6; conflict and server-UI before 2d2a430c).
    const history = [
      'await b.page.getByText(new RegExp("latest\\\\s+" + escapeRegExp(head))).waitFor({ timeout: 20000 });',
      'await b.page.locator(".rubric").getByText(head, { exact: false }).first().waitFor({ timeout: 20000 });',
      'result.bEditorBase = await b.page.locator(".editor h3").getByText(new RegExp("base\\\\s+" + escapeRegExp(head)))',
      "typeof result.bHeadAfter === \"string\" && !!result.head && result.bHeadAfter.includes(result.head)],",
      'typeof heading === "string" && new RegExp(`base\\\\s+${escapeRegExp(version ?? "?")}\\\\b`).test(heading) && /\\b1 pending\\b/.test(heading);',
      "typeof read?.heading === \"string\" && new RegExp(`base\\\\s+${head}\\\\b`).test(read.heading)",
      "const versionWord = (version, prefix = \"\") =>",
      "await page.getByText(`latest ${head}`).waitFor();",
      "await page.locator(\"li\", { hasText: head }).waitFor();",
      // A constant interpolated is allowed only when the file defines it as a string literal.
      "const HEAD = await headOf(PROJECT);\nawait page.getByText(`latest ${HEAD}`).waitFor();",
      "const PROJECT = \"spa-server-ui\";\nawait page.getByTitle(`Forget ${PROJECT} at ${head}`).click();",
      "await page.getByTitle(`Forget ${PROJECT}`).click(); // PROJECT defined nowhere in this source",
      // The multi-process tier's presence test before this scan reached it: exact on an array, but unreadable as such.
      "presence.rejoined = await views((seen) => seen.every((v) => named(v).includes(leaver)), USERS - 1);",
    ];
    for (const line of history) expect(handWrittenMatches(line), line).not.toEqual([]);
  });

  it("allows literals and versionWord, and ignores comments", () => {
    const allowed = [
      "await page.getByText(/base .*(trunk|v)/i).waitFor({ timeout: 60000 });",
      "await page.getByText(/\\d+ pending/).waitFor({ state: \"detached\", timeout: 30000 });",
      'await b.page.locator(".editor h3").getByText(versionWord(head, "base"))',
      'if (t.toLowerCase().includes("presence") && (t.includes("400") || t.includes("failed"))) failures.push(t);',
      "statuses.includes(409)",
      "versionWord(result.head).test(result.bHeadAfter)",
      "// the old match was new RegExp(`base\\\\s+${head}`), and getByText(head)",
      "/** getByText(head) is a substring match */",
      'const url = "http://localhost/x"; // getByText(head) here would be wrong',
      'const PROJECT = "spa-server-ui";\nawait page.getByTitle(`Forget ${PROJECT}`).first().click({ timeout: 15000 });',
      "presence.rejoined = await views((seen) => seen.every((v) => named(v).some((user) => user === leaver)), USERS - 1);",
    ];
    for (const line of allowed) expect(handWrittenMatches(line), line).toEqual([]);
  });

  it.each(RUNNERS)("%s matches page text only by literal or versionWord", (runner) => {
    const source = readFileSync(join(E2E, runner), "utf8");
    expect(handWrittenMatches(source)).toEqual([]);
    // A runner that uses the helper gets it from the one place it is defined.
    if (/\bversionWord\s*\(/.test(codeLines(source).join("\n"))) {
      expect(source).toMatch(/import\s*\{[^}]*\bversionWord\b[^}]*\}\s*from\s*"\.\/spa-apps\.mjs"/);
    }
  });
});
