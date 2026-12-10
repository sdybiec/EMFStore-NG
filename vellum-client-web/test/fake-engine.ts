import type { MergeCoreBundle, WorkspaceSession } from "../src/runtime/engine.js";

/**
 * A faithful stand-in for the transpiled engine at the *orchestration* level: it models base state vs pending vs
 * version (so `baseProject` / reopen round-trips and `changePackageJson` behave), without the real merge algebra —
 * which the real transpiled engine drives through the same host/worker in the `vellum-engine-mergecore` Node harnesses.
 * Shared by the runtime tests that pin store/transport orchestration.
 */
export class FakeBundle implements MergeCoreBundle {
  /**
   * The four arguments the real `mergeJson` takes, even though this stub ignores them.
   *
   * It was declared zero-arg — which `implements MergeCoreBundle` should have rejected, and did not, because no
   * test file in this package was typechecked until now. The cost was not theoretical: `RebasingBundle` in
   * `branch-merge.test.ts` overrides this with the *real* four-argument signature, and a subclass cannot widen a
   * parameter list its base narrowed. The override was silently incompatible with its own base class.
   */
  mergeJson(_baseJson: string, _localJson: string, _incomingJson: string, _policy: string): string {
    return "{}";
  }
  maxSeverity(a: string, b: string): string {
    return a >= b ? a : b;
  }
  openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new FakeSession(JSON.parse(baseJson), baseVersion);
  }

  /**
   * A **fake** digest: deterministic, order-insensitive at the top level, and not SHA-256.
   *
   * <p>Deliberately not an attempt at the real thing. The real digest's correctness is a cross-boundary claim
   * proven by the parity gate against the transpiled engine; a second approximation here could only drift from
   * it, and would be the exact defect the digest exists to detect, reproduced in its own test double. What tests
   * using this fake need is a *stable* value that changes when the model changes — enough to tell "agreed" from
   * "drifted" — and that is all this provides.
   *
   * <p>The `fake:` prefix is load-bearing for the same reason `sha256:` is on the real one: a digest that lies
   * about what produced it is worse than one with no prefix at all, and a `fake:` value appearing anywhere it
   * should not is then obvious rather than plausible.
   */
  digestJson(projectJson: string): string {
    const text = this.canonicalFormJson(projectJson);
    let h = 0;
    for (let i = 0; i < text.length; i++) {
      h = (Math.imul(h, 31) + text.charCodeAt(i)) | 0;
    }
    return `fake:${(h >>> 0).toString(16).padStart(8, "0")}`;
  }

  canonicalFormJson(projectJson: string): string {
    const sortKeys = (v: unknown): unknown => {
      if (Array.isArray(v)) return v.map(sortKeys);
      if (v === null || typeof v !== "object") return v;
      const o = v as Record<string, unknown>;
      return Object.fromEntries(Object.keys(o).sort().map((k) => [k, sortKeys(o[k])]));
    };
    return JSON.stringify(sortKeys(JSON.parse(projectJson)));
  }

  /**
   * Not implemented: this fake exists for the merge/sync verbs and conformance is not one of them.
   *
   * <p>Throwing rather than answering `{"violations":[]}`, for the reason the fake digest carries a `fake:`
   * prefix: a double that silently reports a model conformant is worse than one that cannot answer at all. A
   * test that needs real verdicts uses the parity corpus against the transpiled bundle, or a validator built
   * over a real schema.
   */
  validateJson(): string {
    throw new Error("this fake engine does not validate conformance; see run-parity-conformance.mjs");
  }
}

export class FakeSession implements WorkspaceSession {
  private pendingOps: unknown[] = [];
  private abortedIncoming: unknown[] | null = null;
  private abortedHead: string | null = null;
  constructor(
    private baseState: unknown,
    private version: string,
  ) {}
  recordAll(opsJson: string): void {
    this.pendingOps.push(...(JSON.parse(opsJson) as unknown[]));
  }
  applyIncoming(incomingJson: string, policy: string, headVersion: string): string {
    return this.reconcile(JSON.parse(incomingJson) as unknown[], policy, headVersion);
  }
  private reconcile(incoming: unknown[], policy: string, headVersion: string): string {
    if (policy !== "AbortOnHardConflict") {
      this.baseState = { head: headVersion, from: this.baseState }; // stand-in for base + incoming
      this.pendingOps = incoming; // rebased local
      this.version = headVersion;
      this.abortedIncoming = null;
      this.abortedHead = null;
      return JSON.stringify({ status: "MERGED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
    }
    this.abortedIncoming = incoming; // remember for resolve()
    this.abortedHead = headVersion;
    return JSON.stringify({ status: "ABORTED", decisionCount: incoming.length, mergedProject: this.project0(), mergedPending: this.pendingOps });
  }
  previewIncoming(incomingJson: string, policy: string): string {
    // Dry run: report the would-be outcome WITHOUT touching any session state.
    const incoming = JSON.parse(incomingJson) as unknown[];
    const merged = policy !== "AbortOnHardConflict";
    return JSON.stringify({
      status: merged ? "MERGED" : "ABORTED",
      decisionCount: incoming.length,
      conflicts: merged ? [] : [{ local: this.pendingOps, incoming }],
      mergedProject: { base: { head: "preview", from: this.baseState }, pending: incoming },
      mergedPending: incoming,
    });
  }
  conflicts(): string {
    return JSON.stringify(this.abortedIncoming ? [{ local: this.pendingOps, incoming: this.abortedIncoming }] : []);
  }
  resolve(policy: string): string {
    if (this.abortedIncoming === null) {
      return JSON.stringify({ status: "UP_TO_DATE", decisionCount: 0, mergedProject: this.project0(), mergedPending: this.pendingOps });
    }
    return this.reconcile(this.abortedIncoming, policy, this.abortedHead!);
  }
  private project0(): unknown {
    return { base: this.baseState, pending: this.pendingOps };
  }
  project(): string {
    return JSON.stringify(this.project0());
  }
  pending(): string {
    return JSON.stringify(this.pendingOps);
  }
  baseProject(): string {
    return JSON.stringify(this.baseState);
  }
  changePackageJson(author: string, message: string): string {
    return JSON.stringify({ operations: this.pendingOps, logMessage: { author, timestamp: null, message } });
  }
  baseVersion(): string {
    return this.version;
  }
  hasPending(): boolean {
    return this.pendingOps.length > 0;
  }
  markCommitted(newVersion: string): void {
    // A commit moves the base, as it does in the real engine: the pending edits are in it now.
    this.baseState = { head: newVersion, from: this.baseState };
    this.pendingOps = [];
    this.version = newVersion;
  }
  /** The stand-in for applying a journal entry: the same base move an update or a commit makes, by version. */
  advanceBase(_opsJson: string, newVersion: string): void {
    if (this.pendingOps.length > 0) throw new Error("advanceBase with pending edits");
    this.baseState = { head: newVersion, from: this.baseState };
    this.version = newVersion;
  }
  revert(): void {
    this.pendingOps = [];
    this.abortedIncoming = null;
    this.abortedHead = null;
  }
}

/**
 * A session that **materializes** the ops it records into a `{ elements: [...] }` project — the shape `WireCodec`
 * encodes ({@link WorkspaceDirectory.of} reads the same one) and the shape `file-nodes.ts` reads.
 *
 * {@link FakeBundle}, which the other runtime tests share, deliberately models base-vs-pending orchestration and
 * returns an opaque `{ base, pending }` for `project()`. That is the right fake for those tests and the wrong one
 * here: every attachment read — `list`, `referencedHashes`, `evictUnreferenced` — goes through the *element list*, so
 * a fake that never builds one would pass while the real engine failed. Only the three op families a `File` node uses
 * are applied; anything else is recorded and ignored, because no caller depends on it. Used by
 * `test/attachments.test.ts` and by the cookbook's attachment recipe.
 */
export class FileAwareSession extends FakeSession {
  private elements: Array<Record<string, unknown>> = [];

  override recordAll(opsJson: string): void {
    super.recordAll(opsJson);
    for (const op of JSON.parse(opsJson) as Array<Record<string, any>>) {
      if (op.op === "createDelete" && op.isDelete === false) {
        this.elements.push(...(op.elements as Array<Record<string, unknown>>));
      } else if (op.op === "createDelete" && op.isDelete === true) {
        const gone = new Set((op.elements as Array<{ id: string }>).map((e) => e.id));
        this.elements = this.elements.filter((e) => !gone.has(e.id as string));
      } else if (op.op === "singleRef") {
        const target = this.find(op.element);
        if (target) (target.references as Record<string, string[]>)[op.feature] = op.newValue === null ? [] : [op.newValue];
      } else if (op.op === "attribute") {
        const target = this.find(op.element);
        if (target) (target.attributes as Record<string, unknown>)[op.feature] = op.newValue;
      }
    }
  }

  override project(): string {
    return JSON.stringify({ elements: this.elements });
  }

  override revert(): void {
    super.revert();
    this.elements = []; // the pending ops built every element here, so discarding them empties the project
  }

  private find(id: string): Record<string, unknown> | undefined {
    return this.elements.find((e) => e.id === id);
  }
}

export class FileAwareBundle extends FakeBundle {
  override openSession(baseJson: string, _projectId: string, baseVersion: string): WorkspaceSession {
    return new FileAwareSession(JSON.parse(baseJson), baseVersion);
  }
}
