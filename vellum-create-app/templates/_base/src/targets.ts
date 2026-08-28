/** A string-valued attribute on some element — a safe, schema-agnostic edit target derived from the live state. */
export interface StringTarget {
  element: string;
  feature: string;
  current: string;
}

/** A wire string value `{ k: "s", v }`. */
function isStringValue(v: unknown): v is { k: "s"; v: string } {
  return !!v && typeof v === "object" && (v as { k?: unknown }).k === "s" && typeof (v as { v?: unknown }).v === "string";
}

/**
 * Scans the working project for string attributes — elements carry `attributes: { feature: { k, v } }`. Reading the
 * live value means the edit we build has a faithful `oldValue`, so the change package is valid against the current
 * head (exactly how the torture harness derives edits from each actor's live state).
 */
export function stringTargets(project: unknown): StringTarget[] {
  const elements = (project as { elements?: unknown[] } | null)?.elements;
  if (!Array.isArray(elements)) return [];
  const out: StringTarget[] = [];
  for (const el of elements) {
    const e = el as { id?: unknown; attributes?: Record<string, unknown> };
    if (typeof e.id !== "string" || !e.attributes) continue;
    for (const [feature, value] of Object.entries(e.attributes)) {
      if (isStringValue(value)) out.push({ element: e.id, feature, current: value.v });
    }
  }
  return out;
}
