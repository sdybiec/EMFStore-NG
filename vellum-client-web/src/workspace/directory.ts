/**
 * The browser workspace **directory** (ADR 0015 phase 4) — a read-only navigator over a project's element graph, the
 * browser realization of the Java `WorkspaceSdk.dir()` → `DirectoryFacade`. It wraps the working project (the value
 * `WorkspaceFacade.project()` returns) and lets a UI walk its structure: list the elements, inspect one node (type,
 * attributes, outgoing references, and who references it), and expand a reference subtree.
 *
 * <p>The neutral wire model (spec §4.1) is *the attributed containment graph*, but references are carried uniformly on
 * the wire — a reference is `{ feature: [targetId, …] }` with no containment flag (which features are containment is
 * metamodel knowledge the browser engine is agnostic to). So this directory navigates by the reference graph itself:
 * "children" are the elements a node references, and {@link roots} are the elements nothing references — the natural
 * top of the forest. It never fetches or mutates; construct it from an already-loaded project.
 */

/** The wire shape of one element (a subset — only the fields the directory reads). */
interface WireElement {
  id: string;
  type: string;
  attributes?: Record<string, unknown>;
  references?: Record<string, string[]>;
}

/** A node view: the element plus its incoming reference edges. */
export interface DirNode {
  id: string;
  type: string;
  attributes: Record<string, unknown>;
  /** Outgoing references by feature — the ids this element points at. */
  references: Record<string, string[]>;
  /** Incoming reference edges — which elements (via which feature) point at this one. */
  referencedBy: Array<{ id: string; feature: string }>;
}

/** A reference subtree: a node and its referenced children, expanded recursively (cycles are shown once, not re-expanded). */
export interface DirTree {
  id: string;
  type: string;
  children: DirTree[];
  /** True when this node was already on the path above it — a cycle/shared node shown as a leaf rather than re-expanded. */
  truncated?: boolean;
}

export class WorkspaceDirectory {
  private readonly byId = new Map<string, WireElement>();
  private readonly incoming = new Map<string, Array<{ id: string; feature: string }>>();

  private constructor(elements: WireElement[]) {
    for (const el of elements) {
      this.byId.set(el.id, el);
    }
    for (const el of elements) {
      for (const [feature, ids] of Object.entries(el.references ?? {})) {
        for (const target of ids) {
          (this.incoming.get(target) ?? this.incoming.set(target, []).get(target)!).push({ id: el.id, feature });
        }
      }
    }
  }

  /** Builds a directory from a working project (`{ elements: [...] }`), as returned by `WorkspaceFacade.project()`. */
  static of(project: unknown): WorkspaceDirectory {
    const elements = (project as { elements?: WireElement[] } | null)?.elements;
    return new WorkspaceDirectory(Array.isArray(elements) ? elements : []);
  }

  /** Every element as `{ id, type }`, in project order. */
  all(): Array<{ id: string; type: string }> {
    return [...this.byId.values()].map((e) => ({ id: e.id, type: e.type }));
  }

  /** Whether an element is present. */
  has(id: string): boolean {
    return this.byId.has(id);
  }

  /** The node view for an id, or null if absent. */
  node(id: string): DirNode | null {
    const el = this.byId.get(id);
    if (!el) return null;
    return {
      id: el.id,
      type: el.type,
      attributes: el.attributes ?? {},
      references: el.references ?? {},
      referencedBy: this.incoming.get(id) ?? [],
    };
  }

  /** The ids this element references, flattened across all reference features (its outgoing edges), de-duplicated. */
  children(id: string): string[] {
    const el = this.byId.get(id);
    if (!el) return [];
    const out: string[] = [];
    const seen = new Set<string>();
    for (const ids of Object.values(el.references ?? {})) {
      for (const target of ids) {
        if (!seen.has(target)) {
          seen.add(target);
          out.push(target);
        }
      }
    }
    return out;
  }

  /** The elements nothing references — the natural top of the reference forest. */
  roots(): string[] {
    return [...this.byId.keys()].filter((id) => (this.incoming.get(id) ?? []).length === 0);
  }

  /**
   * Expands the reference subtree rooted at `id` (guarding cycles: a node already on the path above is a truncated
   * leaf). Returns null if `id` is absent. Only ids present in the project are expanded (a dangling reference is
   * skipped).
   */
  subtree(id: string): DirTree | null {
    if (!this.byId.has(id)) return null;
    return this.expand(id, new Set());
  }

  private expand(id: string, path: Set<string>): DirTree {
    const el = this.byId.get(id)!;
    if (path.has(id)) {
      return { id, type: el.type, children: [], truncated: true };
    }
    const nextPath = new Set(path).add(id);
    const children = this.children(id)
      .filter((child) => this.byId.has(child)) // skip dangling references
      .map((child) => this.expand(child, nextPath));
    return { id, type: el.type, children };
  }
}
