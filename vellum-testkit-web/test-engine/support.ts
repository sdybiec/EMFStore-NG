import { loadEngineBundle } from "../node/engine.mjs";
// This repository's own rule for anything that runs the transpiled engine: refuse a bundle older than its sources.
// BUNDLE_DIR is what an app's `engine-bundle-dir.mjs` names; taken from there so this file states no version.
// @ts-expect-error - plain .mjs guard shared by every harness; no types are published for it, on purpose.
import { BUNDLE_DIR, requireFreshEngineBundle } from "../../vellum-engine-mergecore/parity/freshness.mjs";
import type { EngineBundle, TestProject } from "../src/index.js";

export { BUNDLE_DIR };

let loaded: EngineBundle | null = null;

/** The real engine, loaded once for the run. */
export function engine(): EngineBundle {
  if (!loaded) {
    requireFreshEngineBundle();
    loaded = loadEngineBundle(BUNDLE_DIR);
  }
  return loaded;
}

// ---- a small library: items in a containment list, a two-way mentor/mentees pair, a derived count -------------------

const feature = (n: string, k: string, up: number, extra: Record<string, unknown> = {}) => ({
  n, k, lo: 0, up, m: up !== 1, t: k === "ATTRIBUTE" ? "EString" : "Item", vk: "UNCHECKED", el: [], hd: false, un: false,
  rt: k === "ATTRIBUTE" ? null : "Item", ...extra,
});

/** The conformance schema of that library, in the JSON a server returns from `GET /projects/{id}/conformanceSchema`. */
export const LIBRARY_SCHEMA = {
  mm: "mm:testkit-library",
  c: [
    {
      n: "Library", ab: false, ct: ["Library"],
      df: ["name", "items", "count"], // `count` is declared and not stored: a derived feature
      f: [feature("name", "ATTRIBUTE", 1), feature("items", "REFERENCE", -1, { cn: true, uq: true })],
    },
    {
      n: "Item", ab: false, ct: ["Item"],
      df: ["title", "mentor", "mentees", "tags", "children"],
      f: [
        feature("title", "ATTRIBUTE", 1),
        feature("children", "REFERENCE", -1, { cn: true, uq: true }),
        feature("mentor", "REFERENCE", 1, { op: "mentees" }),
        feature("mentees", "REFERENCE", -1, { op: "mentor", uq: true }),
        feature("tags", "REFERENCE", -1, { uq: true }),
      ],
    },
  ],
  a: [],
};

const element = (id: string, type: string, attributes: Record<string, string> = {}, references: Record<string, string[]> = {}) => ({
  id, type, references,
  attributes: Object.fromEntries(Object.entries(attributes).map(([f, v]) => [f, { k: "s", v }])),
});

/** A library holding `i0`, `i1`, `i2`. */
export function library(): TestProject {
  return {
    elements: [
      element("lib", "Library", { name: "Central" }, { items: ["i0", "i1", "i2"] }),
      element("i0", "Item", { title: "zero" }),
      element("i1", "Item", { title: "one" }),
      element("i2", "Item", { title: "two" }),
    ],
  };
}

// ---- operations, in the wire format an app writes -------------------------------------------------------------------

export const setRef = (el: string, f: string, to: string | null, from: string | null = null) =>
  ({ op: "singleRef", element: el, feature: f, bidirectional: false, opposite: null, oldValue: from, newValue: to });
export const addRef = (el: string, f: string, target: string, index = 0) =>
  ({ op: "multiRef", element: el, feature: f, bidirectional: false, opposite: null, isAdd: true, index, values: [target], unique: true });
export const removeRef = (el: string, f: string, target: string, index = 0) =>
  ({ op: "multiRef", element: el, feature: f, bidirectional: false, opposite: null, isAdd: false, index, values: [target], unique: true });
export const setAttr = (el: string, f: string, to: string, from: string | null = null) =>
  ({ op: "attribute", element: el, feature: f, oldValue: from === null ? null : { k: "s", v: from }, newValue: { k: "s", v: to } });
export const reparent = (child: string, oldParent: string, oldFeature: string, oldIndex: number, newParent: string, newFeature: string, newIndex = 0) =>
  ({ op: "reparent", child, oldParent, oldFeature, oldIndex, newParent, newFeature, newIndex });
export const deleteItem = (id: string, title: string) =>
  ({ op: "createDelete", isDelete: true, elements: [{ ...element(id, "Item", { title }), maps: {}, featureMaps: {}, multiAttributes: {} }] });
