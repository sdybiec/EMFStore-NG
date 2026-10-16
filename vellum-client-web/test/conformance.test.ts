import { readFileSync, readdirSync } from "node:fs";
import { join, resolve } from "node:path";
import { describe, expect, it } from "vitest";
import {
  ConformanceGateway,
  ConformanceValidator,
  conformanceValidatorFor,
  type ConformanceEngine,
} from "../src/conformance.js";
import { VellumTransport } from "../src/transport.js";
import { fixedCorrelation, mockFetch } from "./support.js";

const BASE = "https://vellum.example";

function gateway(mf: ReturnType<typeof mockFetch>): ConformanceGateway {
  return new ConformanceGateway(
    new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation }),
  );
}

/**
 * The parity corpus `ConformanceParityFixturesTest` generates — the goldens the transpiled validator is held to
 * in CI, read here so the TypeScript glue is exercised against the shapes the real engine actually returns rather
 * than against shapes invented for this file.
 */
const corpus = (() => {
  const dir = resolve(__dirname, "..", "parity", "conformance");
  return readdirSync(dir)
    .filter((f) => f.endsWith(".json"))
    .sort()
    .map((f) => JSON.parse(readFileSync(join(dir, f), "utf8")) as {
      name: string;
      project: unknown;
      schema: unknown;
      expected: { violations: { code: string; element: string; feature: string | null; message: string }[] };
    });
})();

/**
 * An engine that replays the corpus: given a project and schema it recognises, it answers with the verdict the
 * **JVM validator** produced for that pair.
 *
 * <p>This is not a reimplementation of the rules and must not become one — that is the thing slice 6 exists to
 * avoid. It is a lookup, so these tests check the TypeScript around the engine (the fetch, the grouping, the
 * null-schema case) against real verdicts. Whether the *transpiled* validator produces those verdicts is a
 * different claim with a different gate: `run-parity-conformance.mjs`, which needs the J2CL bundle.
 */
const replayingEngine: ConformanceEngine = {
  validateJson(projectJson: string, schemaJson: string): string {
    const project = JSON.stringify(JSON.parse(projectJson));
    const schema = JSON.stringify(JSON.parse(schemaJson));
    for (const fixture of corpus) {
      if (JSON.stringify(fixture.project) === project && JSON.stringify(fixture.schema) === schema) {
        return JSON.stringify({ violations: fixture.expected.violations });
      }
    }
    throw new Error("no corpus fixture for this project/schema pair; this engine only replays goldens");
  },
};

const fixture = (name: string) => {
  const found = corpus.find((f) => f.name === name);
  if (!found) {
    throw new Error(`fixture ${name} is missing from the parity corpus`);
  }
  return found;
};

describe("ConformanceGateway", () => {
  it("fetches the project's schema as data", async () => {
    const mf = mockFetch({ json: { schema: { mm: "mm:1", c: [], a: [] } } });
    const schema = await gateway(mf).schemaOf("p");
    expect(mf.last().method).toBe("GET");
    expect(mf.last().url).toBe(`${BASE}/projects/p/conformanceSchema`);
    expect(schema).toEqual({ mm: "mm:1", c: [], a: [] });
  });

  it("encodes a project id that contains a slash", async () => {
    const mf = mockFetch({ json: { schema: null } });
    await gateway(mf).schemaOf("team/library");
    expect(mf.last().url).toBe(`${BASE}/projects/team%2Flibrary/conformanceSchema`);
  });

  it("answers null when the server cannot describe what it checks", async () => {
    const mf = mockFetch({ json: { schema: null } });
    expect(await gateway(mf).schemaOf("p")).toBeNull();
  });

  it("builds no validator from a null schema, rather than one that finds nothing", async () => {
    const mf = mockFetch({ json: { schema: null } });
    const validator = await conformanceValidatorFor(gateway(mf), replayingEngine, "p");
    // The whole point: null means "this server cannot tell you the rules", and a validator built anyway would
    // report every project clean -- which is the one misreading that turns a safety feature into a hazard.
    expect(validator).toBeNull();
  });

  it("builds a validator when the server can", async () => {
    const mf = mockFetch({ json: { schema: fixture("clean-every-scalar").schema } });
    const validator = await conformanceValidatorFor(gateway(mf), replayingEngine, "p");
    expect(validator).toBeInstanceOf(ConformanceValidator);
  });
});

describe("ConformanceValidator", () => {
  it("reports nothing for a conformant project", async () => {
    const clean = fixture("clean-every-scalar");
    const validator = new ConformanceValidator(replayingEngine, clean.schema);
    expect(await validator.validate(JSON.stringify(clean.project))).toEqual([]);
    expect(await validator.isConformant(JSON.stringify(clean.project))).toBe(true);
  });

  it("reports one violation per wrong scalar, each naming its feature", async () => {
    const wrong = fixture("mismatch-every-scalar");
    const validator = new ConformanceValidator(replayingEngine, wrong.schema);
    const found = await validator.validate(JSON.stringify(wrong.project));

    expect(found).toHaveLength(wrong.expected.violations.length);
    expect(found.length).toBeGreaterThanOrEqual(10); // every scalar kind, so a lost check is visible
    expect(await validator.isConformant(JSON.stringify(wrong.project))).toBe(false);
    for (const violation of found) {
      expect(violation.code).toBe("type-mismatch");
      expect(violation.feature).toBeTruthy();
      // Every message names the kind the value actually is -- the half a writer needs to fix the edit, and the
      // half J2CL's Double.toString could change without changing any verdict.
      expect(violation.message).toMatch(/, got \w+$/);
    }
    // A custom datatype is not a type check at all: it travels as its factory string, so the rule is about the
    // carrier rather than the Java class, and its message says so instead of naming an expected type.
    expect(found.find((v) => v.feature === "aCustom")!.message)
      .toBe("a 'Isbn' value travels as its factory string, got Integer");
  });

  it("groups violations by element, which is the shape an editor decorates", async () => {
    const types = fixture("unknown-abstract-and-undeclared");
    const validator = new ConformanceValidator(replayingEngine, types.schema);
    const grouped = await validator.byElement(JSON.stringify(types.project));

    // Three elements, each with its own problem: an unknown type, an abstract type, an undeclared feature.
    expect(grouped.size).toBe(3);
    expect([...grouped.keys()].sort()).toEqual(["abs", "extra", "ghost"]);
    expect(grouped.get("ghost")![0]!.code).toBe("unknown-type");
    expect(grouped.get("abs")![0]!.code).toBe("abstract-type");
    expect(grouped.get("extra")![0]!.code).toBe("undeclared-feature");
    // An element-level violation carries no feature; a feature-level one does. An editor needs both.
    expect(grouped.get("ghost")![0]!.feature).toBeNull();
    expect(grouped.get("extra")![0]!.feature).toBe("nosuch");
  });

  it("keeps a legal subtype reference legal", async () => {
    const references = fixture("references");
    const validator = new ConformanceValidator(replayingEngine, references.schema);
    const found = await validator.validate(JSON.stringify(references.project));

    // Four targets, two of them fine: the exact type and the SUBTYPE. A conformsTo set that had lost its
    // supertypes would report the subtype too, and this is the assertion that would catch it.
    expect(found).toHaveLength(2);
    expect(found.map((v) => v.code).sort()).toEqual(["dangling-reference", "type-mismatch"]);
    expect(found.some((v) => v.message.includes("Novelist"))).toBe(false);
  });

  it("does not report the two deliberate under-reports", async () => {
    const under = fixture("required-under-reports");
    const validator = new ConformanceValidator(replayingEngine, under.schema);
    const found = await validator.validate(JSON.stringify(under.project));

    // A required feature whose type has a default, and a required unsettable one: EMF reports neither, and
    // reporting them here would make a client refuse writes the server accepts -- the worse failure.
    expect(found).toHaveLength(1);
    expect(found[0]!.feature).toBe("plainlyRequired");
  });

  it("treats a reply with no violations field as clean rather than throwing", async () => {
    const terse: ConformanceEngine = { validateJson: () => JSON.stringify({}) };
    expect(await new ConformanceValidator(terse, {}).validate("{}")).toEqual([]);
  });

  it("accepts an engine that answers asynchronously, which the worker RPC does", async () => {
    const clean = fixture("clean-every-scalar");
    const viaWorker: ConformanceEngine = {
      validateJson: async () => JSON.stringify({ violations: [] }),
    };
    expect(await new ConformanceValidator(viaWorker, clean.schema)
      .validate(JSON.stringify(clean.project))).toEqual([]);
  });
});
