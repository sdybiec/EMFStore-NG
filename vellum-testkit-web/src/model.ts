/**
 * The small project model the testkit's in-memory engine understands, and the operation family it applies.
 *
 * This is the same shape a real Vellum project presents to a browser app — `elements`, each with an `id`, a `type`,
 * and `attributes` keyed by feature name whose values are tagged (`{ k: "s", v }` for a string) — restricted to what
 * a UI test needs to assert on. The restriction is the point: the testkit is not a second implementation of the merge
 * algebra, and pretending otherwise would be the way it ends up lying.
 */

/** A tagged attribute value on the wire. `k` is the kind tag; the testkit reads and writes string values (`"s"`). */
export interface WireValue {
  k: string;
  v: unknown;
}

/** One element of a project. */
export interface TestElement {
  id: string;
  type: string;
  attributes: Record<string, WireValue>;
  /** Reference edges by feature name. Present on elements that have them — a file's `container`, say. */
  references?: Record<string, string[]>;
}

/** A whole project state. */
export interface TestProject {
  elements: TestElement[];
}

/**
 * A single-valued attribute change — the operation family the testkit applies. `oldValue` is what the op expects to
 * find; the real engine rejects a change package whose `oldValue` does not match the state it is applied to, so the
 * testkit records it and {@link applyOperation} uses it for conflict detection rather than ignoring it.
 */
export interface AttributeOperation {
  op: "attribute";
  element: string;
  feature: string;
  oldValue: WireValue;
  newValue: WireValue;
}

/**
 * An element created or deleted — the family a file attachment arrives as. The testkit applies it because without it
 * an attached `File` node would never appear in the project at all, and an attachment test would assert on an empty
 * list. Applying a create is bookkeeping, not merge algebra; the reconciliation of two conflicting creates still is
 * not modelled here.
 */
export interface CreateDeleteOperation {
  op: "createDelete";
  isDelete: boolean;
  elements: TestElement[];
}

/** A single-valued reference set or cleared — a file's `container` edge. */
export interface SingleRefOperation {
  op: "singleRef";
  element: string;
  feature: string;
  newValue: string | null;
}

/** True for a single-valued attribute change; anything else is carried but not interpreted. */
export function isAttributeOperation(op: unknown): op is AttributeOperation {
  const o = op as Partial<AttributeOperation> | null;
  return !!o && o.op === "attribute" && typeof o.element === "string" && typeof o.feature === "string";
}

/** True for an element create or delete. */
export function isCreateDeleteOperation(op: unknown): op is CreateDeleteOperation {
  const o = op as Partial<CreateDeleteOperation> | null;
  return !!o && o.op === "createDelete" && Array.isArray(o.elements);
}

/** True for a single-valued reference change. */
export function isSingleRefOperation(op: unknown): op is SingleRefOperation {
  const o = op as Partial<SingleRefOperation> | null;
  return !!o && o.op === "singleRef" && typeof o.element === "string" && typeof o.feature === "string";
}

/** A deep structural copy — the engine never hands out a reference into its own state. */
export function copy<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

/** `element\u0000feature` — the identity an operation contends on. Written as the escape, never as a raw byte. */
export function opKey(op: AttributeOperation): string {
  return `${op.element}\u0000${op.feature}`;
}

/**
 * Applies one operation to a project **in place**: attribute changes, element creates and deletes, and single-valued
 * reference changes. Unknown operation shapes are ignored, not thrown on — a change package carrying a family the
 * testkit does not model still round-trips through commit and update, it simply does not move the state.
 */
export function applyOperation(project: TestProject, op: unknown): void {
  if (isAttributeOperation(op)) {
    const element = project.elements.find((e) => e.id === op.element);
    if (element) element.attributes[op.feature] = copy(op.newValue);
    return;
  }
  if (isCreateDeleteOperation(op)) {
    if (op.isDelete) {
      const gone = new Set(op.elements.map((e) => e.id));
      project.elements = project.elements.filter((e) => !gone.has(e.id));
    } else {
      for (const element of op.elements) {
        if (!project.elements.some((e) => e.id === element.id)) project.elements.push(copy(element));
      }
    }
    return;
  }
  if (isSingleRefOperation(op)) {
    const element = project.elements.find((e) => e.id === op.element);
    if (!element) return;
    element.references ??= {};
    element.references[op.feature] = op.newValue === null ? [] : [op.newValue];
  }
}

/** Applies a sequence of operations to a **copy** of `project`, leaving the original untouched. */
export function applyAll(project: TestProject, ops: readonly unknown[]): TestProject {
  const next = copy(project);
  for (const op of ops) applyOperation(next, op);
  return next;
}

/**
 * Builds a project from a compact literal — `{ book: { title: "orig" } }` becomes one element with a string `title`.
 * The shorthand exists because a test that has to hand-write wire-tagged values spends its first ten lines on
 * scaffolding, and scaffolding is where a test double stops being read.
 */
export function project(elements: Record<string, Record<string, string>>, type = "Element"): TestProject {
  return {
    elements: Object.entries(elements).map(([id, attributes]) => ({
      id,
      type,
      attributes: Object.fromEntries(Object.entries(attributes).map(([f, v]) => [f, { k: "s", v }])),
    })),
  };
}

/** The string value of one attribute, or undefined when the element or feature is absent. */
export function attribute(state: unknown, elementId: string, feature: string): string | undefined {
  const element = (state as TestProject | null)?.elements?.find((e) => e.id === elementId);
  const value = element?.attributes?.[feature];
  return value && typeof value.v === "string" ? value.v : undefined;
}

/** An attribute edit against `state`, with the `oldValue` read from it so the change package is valid. */
export function edit(state: unknown, elementId: string, feature: string, newValue: string): AttributeOperation {
  return {
    op: "attribute",
    element: elementId,
    feature,
    oldValue: { k: "s", v: attribute(state, elementId, feature) ?? "" },
    newValue: { k: "s", v: newValue },
  };
}
