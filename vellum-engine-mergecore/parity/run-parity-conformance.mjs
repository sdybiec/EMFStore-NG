/**
 * Conformance parity harness (§14.1, ADR 0019 slice 6): proves that the **transpiled** validator reaches the same
 * verdicts as the JVM one, over the corpus `ConformanceParityFixturesTest` generates.
 *
 * <h2>What this gate adds that the design does not already give</h2>
 * Slice 6 deliberately does not put a second validator in the browser. The rules live in one transpilable Java
 * class, the EMF side projects an `.ecore` into data, and both runtimes run that class over that projection — so
 * there is no second implementation to diverge *in the source*.
 *
 * <p>What is left is the compiler. The merge gate next door exists because J2CL has already been measured not to
 * reproduce the JVM in one place: `Double.toString` defers to JavaScript's number-to-string algorithm, so `1.0`
 * came out as `1`. The conformance validator is exactly the shape that could meet the same class of divergence —
 * its type checks are `instanceof` over a closed set of boxed types, and its messages embed the expected kind and
 * the value's. "The same class, so the same answer" is a claim about the source; this is the claim about the
 * build.
 *
 * <p>The corpus is chosen for that: every scalar kind correct, every scalar kind wrong, numeric boundaries
 * (`Long.MAX_VALUE`, `1.0e21`, `BigDecimal`), enum membership, bounds, references including a legal **subtype**
 * reference, and the two deliberate under-reports — each of which a validator that had quietly lost a check would
 * get wrong.
 *
 * <p>Regenerate the corpus with:
 *   mvn test -pl repository-core -Dtest=ConformanceParityFixturesTest -Dvellum.parity.write=true
 *
 *   node vellum-engine-mergecore/parity/run-parity-conformance.mjs
 */
import { existsSync, readFileSync, readdirSync } from "node:fs";
import { join, resolve, dirname } from "node:path";
import { fileURLToPath } from "node:url";
import { loadMergeCoreBundle } from "./load-bundle.mjs";

const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), "..", "..");
const dir = resolve(repoRoot, "vellum-client-web/parity/conformance");

if (!existsSync(dir)) {
  console.error(
    `conformance corpus not found at ${dir} — regenerate it:\n`
      + "  mvn test -pl repository-core -Dtest=ConformanceParityFixturesTest -Dvellum.parity.write=true",
  );
  process.exit(1);
}

const fixtures = readdirSync(dir)
  .filter((f) => f.endsWith(".json"))
  .sort()
  .map((f) => ({ file: f, fixture: JSON.parse(readFileSync(join(dir, f), "utf8")) }));

// Polarity, for the reason the digest corpus states it: a corpus of only violating cases is satisfied by a
// validator that reports everything, and one of only clean cases by a validator that reports nothing. A gate that
// cannot tell those apart is not a gate.
const violating = fixtures.filter(({ fixture }) => fixture.expected.violations.length > 0).length;
if (fixtures.length < 6 || violating < 5 || fixtures.length - violating < 1) {
  console.error(
    `conformance corpus has ${fixtures.length} fixture(s), ${violating} violating — expected at least 6 with at `
      + "least 5 violating and 1 clean. A corpus this thin cannot distinguish a working validator from one that "
      + "lost its type checks.",
  );
  process.exit(1);
}

const bundle = loadMergeCoreBundle();
if (typeof bundle.validateJson !== "function") {
  console.error(
    "the transpiled bundle has no validateJson — the browser closure is stale, or MergeCoreBundle's conformance "
      + "entry point did not survive the transpile. Rebuild with -Pweb-engine-mergecore.",
  );
  process.exit(1);
}

let failures = 0;
let checked = 0;

for (const { file, fixture } of fixtures) {
  const actual = JSON.parse(
    bundle.validateJson(JSON.stringify(fixture.project), JSON.stringify(fixture.schema)),
  );
  // Order-insensitive comparison on a stable rendering. The two runtimes walk a project's elements in the same
  // order today, and a gate that failed on iteration order would fail for a reason that is not a divergence in
  // the rules — which is the kind of noise that gets a gate switched off.
  const render = (violations) =>
    violations
      .map((v) => `${v.code}|${v.element}|${v.feature ?? ""}|${v.message}`)
      .sort()
      .join("\n");
  const expected = render(fixture.expected.violations);
  const got = render(actual.violations ?? []);
  checked += fixture.expected.violations.length;
  if (expected !== got) {
    failures++;
    console.error(`\n✗ ${file} (${fixture.description})`);
    console.error("  expected:\n    " + (expected.split("\n").join("\n    ") || "(none)"));
    console.error("  actual:\n    " + (got.split("\n").join("\n    ") || "(none)"));
  } else {
    console.log(`✓ ${file} — ${fixture.expected.violations.length} violation(s)`);
  }
}

if (failures > 0) {
  console.error(
    `\n${failures} of ${fixtures.length} conformance fixture(s) diverged. The browser and the server run the same `
      + "validator class, so a divergence here is the transpile, not the rules — compare the message text first: "
      + "a value rendered differently by J2CL's Double.toString is the failure this gate has already seen once.",
  );
  process.exit(1);
}

console.log(
  `\nconformance parity: ${fixtures.length} fixture(s), ${checked} violation(s), identical verdicts — `
    + "the transpiled validator agrees with the JVM one.",
);
