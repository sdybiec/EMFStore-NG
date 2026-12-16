import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { create, type EList, type EObject, type EPackage, type EStructuralFeature } from "@sapwood/core";
import { Model, metamodel } from "./support.js";

/**
 * ADR 0022 phase 2, the recorder parity gate. Each script in `parity/scripts.json` is run twice: on the desktop's
 * recorder over a dynamic EMF model, whose operations `parity/RecordDesktop.java` wrote to `parity/desktop/`, and here
 * on the spike's recorder over a Sapwood model. The two must record the same operations, in the same order.
 *
 * The desktop's side is the reference because it is the recorder the merge, the server and every desktop replica were
 * built against: an operation the browser records differently is one those were never tested with.
 */

const DIR = (rel: string) => fileURLToPath(new URL(`../parity/${rel}`, import.meta.url));

interface Step {
  op: string;
  target?: string;
  feature?: string;
  value?: unknown;
  index?: number;
  from?: number;
  to?: number;
  key?: string;
  class?: string;
  as?: string;
  attributes?: Record<string, unknown>;
  map?: string;
  member?: string;
}

const SCRIPTS = (JSON.parse(readFileSync(DIR("scripts.json"), "utf8")) as { scripts: Array<{ name: string; steps: Step[] }> })
  .scripts;
const desktop = (name: string) => (JSON.parse(readFileSync(DIR(`desktop/${name}.json`), "utf8")) as { ops: unknown[] }).ops;

let pkg: EPackage;
beforeAll(async () => {
  pkg = await metamodel();
});

/** Runs `steps` on a fresh seed through Sapwood's API, as an app makes each edit, and returns what was recorded. */
function record(steps: Step[]): { ops: unknown[]; model: Model } {
  const model = new Model(pkg);
  const named = new Map<string, EObject>([["lib", model.lib], ...Object.entries(model.items)]);
  const value = (f: EStructuralFeature, raw: unknown): unknown => {
    if (raw === null || raw === undefined) return null;
    if (typeof raw === "object" && "ref" in raw) return named.get((raw as { ref: string }).ref);
    if (typeof raw === "object" && "enum" in raw) {
      return (f.eType as unknown as { getEEnumLiteral(n: string): unknown }).getEEnumLiteral((raw as { enum: string }).enum);
    }
    return raw;
  };
  const entryOf = (notes: EList<EObject>, key: string) =>
    notes.toArray().find((e) => e.eGet(e.eClass().getEStructuralFeature("key")!) === key);
  for (const step of steps) {
    if (step.op === "create") {
      const made = create(model.cls(step.class!));
      model.resource.setID(made, step.as!); // its name as its ID, as the desktop side does
      named.set(step.as!, made);
      for (const [f, v] of Object.entries(step.attributes ?? {})) made.eSet(model.feature(made, f), value(model.feature(made, f), v));
      continue;
    }
    const target = named.get(step.target!)!;
    switch (step.op) {
      case "set": {
        const f = model.feature(target, step.feature!);
        target.eSet(f, value(f, step.value));
        break;
      }
      case "unset":
        target.eUnset(model.feature(target, step.feature!));
        break;
      case "add": {
        const f = model.feature(target, step.feature!);
        const list = target.eGet(f) as EList<unknown>;
        if (step.index !== undefined) list.addAt(step.index, value(f, step.value));
        else list.add(value(f, step.value));
        break;
      }
      case "remove": {
        const f = model.feature(target, step.feature!);
        (target.eGet(f) as EList<unknown>).remove(value(f, step.value));
        break;
      }
      case "move":
        (target.eGet(model.feature(target, step.feature!)) as EList<unknown>).move(step.to!, step.from!);
        break;
      case "putEntry": {
        // EMap.put: an existing key's value changes in place; a new key is a new entry.
        const notes = model.list(target, step.feature!);
        const existing = entryOf(notes, step.key!);
        if (existing) existing.eSet(existing.eClass().getEStructuralFeature("value")!, step.value);
        else {
          const notesFeature = model.feature(target, step.feature!) as unknown as { eReferenceType: Parameters<typeof create>[0] };
          const entry = create(notesFeature.eReferenceType);
          entry.eSet(entry.eClass().getEStructuralFeature("key")!, step.key);
          entry.eSet(entry.eClass().getEStructuralFeature("value")!, step.value);
          notes.add(entry);
        }
        break;
      }
      case "removeEntry": {
        const notes = model.list(target, step.feature!);
        notes.remove(entryOf(notes, step.key!)!);
        break;
      }
      case "memberAdd":
      case "memberRemove": {
        const list = model.member(target, step.map!, step.member!);
        const v = value(model.feature(target, step.member!), step.value) as EObject;
        if (step.op === "memberAdd") list.add(v);
        else list.remove(v);
        break;
      }
      default:
        throw new Error(`unknown step ${step.op}`);
    }
  }
  return { ops: model.recorder.take(), model };
}

/**
 * Where the two recorders differ on purpose, and exactly how. A difference not listed fails the gate; one listed that
 * stops holding fails it too, so neither side can drift unseen.
 *
 * `attributes`: the desktop records `eUnset` of a non-unsettable enum as a set to its default literal, while its own
 * mapper (`EmfModelMapper`, which reads `eIsSet`) leaves the attribute out. Checked against a real server: the commit
 * lands and head then holds `condition = good` where the desktop's own model holds nothing, so head and that replica
 * no longer have the same digest. The spike records the attribute as absent, the mapper's rule, which keeps them
 * equal. This is a desktop defect, not a reason to copy it.
 */
const KNOWN: Record<string, { index: number; desktop: unknown; spike: unknown }> = {
  attributes: { index: 5, desktop: { k: "s", v: "good" }, spike: null },
};

describe("ADR 0022 phase 2: the spike's recorder records what the desktop's does", () => {
  for (const script of SCRIPTS) {
    it(script.name, () => {
      const { ops, model } = record(script.steps);
      expect(model.recorder.unhandled).toEqual([]);
      const expected = desktop(script.name);
      const known = KNOWN[script.name];
      if (!known) {
        expect(ops).toEqual(expected);
        return;
      }
      // Everything but the one listed newValue agrees; that one differs exactly as recorded above.
      const strip = (list: unknown[]) => list.map((op, i) => (i === known.index ? { ...(op as object), newValue: "<known>" } : op));
      expect(strip(ops)).toEqual(strip(expected));
      expect((expected[known.index] as { newValue: unknown }).newValue).toEqual(known.desktop);
      expect((ops[known.index] as { newValue: unknown }).newValue).toEqual(known.spike);
    });
  }
});
