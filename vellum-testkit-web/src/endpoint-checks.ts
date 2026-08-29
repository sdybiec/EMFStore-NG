import { assertEqual, assertThrows, assertTrue, type ContractCheck } from "./contract-checks.js";

/**
 * The behavioural contract every implementation of the browser sync seam must satisfy — the `SyncEndpoint` that
 * `WorkspaceHost` drives, whether that is the production `RepositoryEndpoint` over `fetch` or a test double.
 *
 * <p><b>Why this exists.</b> `WORKSPACE_CONTRACT` pins the workspace facade; nothing pinned the layer beneath it,
 * and that is where the implementations diverged. `SyncEndpoint` declares `history?()` as optional so a reduced
 * transport may omit it — every fake in the suite implemented it, the shipped `RepositoryEndpoint` did not, and
 * so no browser branch verb worked against a real server while the whole unit suite passed. A capability nobody
 * exercises on both sides is a capability only one side has.
 *
 * <p><b>What is in scope.</b> The verb surface and its state transitions: what `share` establishes, what `commit`
 * advances, what a stale commit is refused with, what `history` and `branches` report about the graph. What is
 * **not** in scope is the merge algebra — settled against the Java goldens by the parity gates — or the wire
 * format, which is `WireCodec`'s business and identical by construction on both sides.
 *
 * <p>The checks are plain async functions rather than a test framework's cases, for the same reason
 * `contract-checks.ts` is: the fake binding runs under vitest, and the live binding runs under the e2e tier's
 * plain Node runner. One list, two runners, no second copy of the assertions.
 */

/** The endpoint verbs a conformant implementation must provide. Optional on the type; required to conform. */
export const REQUIRED_ENDPOINT_MEMBERS = [
  "share",
  "checkout",
  "checkoutVersion",
  "headOf",
  "getChanges",
  "commit",
  "branches",
  "createBranch",
  "history",
] as const;

/** A version and its first parent, as `history` reports it. */
interface VersionLinkish {
  id: string;
  previous?: string;
}

/** What an endpoint check needs: a fresh, empty project id and the endpoint to exercise it through. */
export interface EndpointSubject {
  /** The implementation under test. Typed loosely so a fake need not import the production interface. */
  endpoint: Record<string, (...args: never[]) => unknown>;
  /** A project id that does **not** exist yet — every check shares from scratch, so none inherits another's state. */
  freshProjectId(): string;
  /** The branch to work on; defaults to the seam's default branch. */
  branch?: string;
}

const BASE = {
  elements: [
    {
      id: "book",
      type: "Book",
      attributes: { title: { k: "s", v: "orig" }, pages: { k: "i", v: 100 } },
      references: {},
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ],
};

const log = (message: string) => ({ author: "contract", timestamp: null, message });

/**
 * One attribute edit on the seeded book, shaped as the engine's `changePackageJson` emits it — `{ operations,
 * logMessage }`, not a bare operation array. The distinction is not cosmetic: an implementation that reads
 * `changePackage.operations` accepts a bare array as a commit of *nothing*, so the wrong shape here commits
 * successfully and only shows up as an empty span two checks later. Written the other way round first, and that
 * is exactly how it behaved.
 */
const retitle = (from: string, to: string, message: string) => ({
  operations: [
    { op: "attribute", element: "book", feature: "title", oldValue: { k: "s", v: from }, newValue: { k: "s", v: to } },
  ],
  logMessage: log(message),
});

/** Calls a verb by name, so a check reads the same whichever implementation is bound. */
const call = <T>(s: EndpointSubject, verb: string, ...args: unknown[]): Promise<T> =>
  Promise.resolve((s.endpoint[verb] as unknown as (...a: unknown[]) => T)(...args));

const branchOf = (s: EndpointSubject) => s.branch ?? "trunk";

/** Shares a fresh project and returns `{ projectId, version }`. */
async function seed(s: EndpointSubject): Promise<{ projectId: string; version: string }> {
  const projectId = s.freshProjectId();
  const shared = await call<{ version: string }>(s, "share", projectId, BASE, log("init"));
  return { projectId, version: shared.version };
}

export const ENDPOINT_CONTRACT: ContractCheck[] = [
  {
    name: "implements every verb the contract exercises",
    // First, and deliberately blunt: the defect this contract was written for was a missing method, not a wrong
    // answer. Naming the gap beats letting a later check fail on `endpoint.history is not a function`.
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const missing = REQUIRED_ENDPOINT_MEMBERS.filter((m) => typeof s.endpoint[m] !== "function");
      assertTrue(
        missing.length === 0,
        `this endpoint does not implement ${missing.join(", ")}. Optional on the SyncEndpoint type means a reduced `
          + "transport may omit it, not that a conformant one may — a fake that has it and a real client that does "
          + "not is exactly how the browser shipped unusable branch verbs.",
      );
    },
  },
  {
    name: "share establishes a head that headOf agrees with",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      assertTrue(typeof version === "string" && version.length > 0, "share must return a version id");
      assertEqual(await call(s, "headOf", projectId, branchOf(s)), version, "headOf must report the shared version");
    },
  },
  {
    name: "checkout returns the shared state at the current head",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const out = await call<{ project: unknown; version: string }>(s, "checkout", projectId, branchOf(s));
      assertEqual(out.version, version, "checkout must be at the head share established");
      assertTrue(out.project != null, "checkout must return a project");
    },
  },
  {
    name: "commit advances the head to the version it returns",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const pkg = retitle("orig", "committed", "retitle");
      const receipt = await call<{ version: string }>(
        s, "commit", projectId, branchOf(s), version, pkg, pkg.logMessage,
      );
      assertTrue(receipt.version !== version, "a commit must mint a new version");
      assertEqual(await call(s, "headOf", projectId, branchOf(s)), receipt.version,
        "the head must be the version the receipt named");
    },
  },
  {
    name: "a commit on a stale base is refused",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      await call(s, "commit", projectId, branchOf(s), version, retitle("orig", "first", "first"), log("first"));
      // `version` is now one behind; committing against it must not silently succeed or overwrite.
      await assertThrows(
        () => call(s, "commit", projectId, branchOf(s), version, retitle("orig", "second", "stale"), log("stale")),
        "committing on a stale base must be refused",
      );
    },
  },
  {
    name: "getChanges spans the operations between two versions",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const pkg = retitle("orig", "spanned", "retitle");
      const receipt = await call<{ version: string }>(
        s, "commit", projectId, branchOf(s), version, pkg, pkg.logMessage,
      );
      const span = await call<unknown[]>(s, "getChanges", projectId, version, receipt.version);
      assertTrue(Array.isArray(span) && span.length > 0, "the span between two versions must carry the commit's ops");
    },
  },
  {
    name: "checkoutVersion reaches a superseded version",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      await call(s, "commit", projectId, branchOf(s), version, retitle("orig", "newer", "newer"), log("newer"));
      const old = await call<{ version: string }>(s, "checkoutVersion", projectId, version);
      assertEqual(old.version, version, "checkoutVersion must return the version asked for, not the head");
    },
  },
  {
    name: "branches reports the default branch and where its head points",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const branches = await call<Array<{ name: string; head?: string }>>(s, "branches", projectId);
      const here = branches.find((b) => b.name === branchOf(s));
      assertTrue(here !== undefined, `branches must list ${branchOf(s)}`);
      assertEqual(here?.head, version, "the listed head must be the version share established");
    },
  },
  {
    name: "createBranch forks at the version given and leaves the source branch alone",
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const created = await call<{ name: string; head: string }>(s, "createBranch", projectId, "contract-fork", version);
      assertEqual(created.name, "contract-fork", "createBranch must report the branch it made");
      assertEqual(await call(s, "headOf", projectId, "contract-fork"), version, "the fork must start at the fork point");
      assertEqual(await call(s, "headOf", projectId, branchOf(s)), version, "forking must not move the source branch");
    },
  },
  {
    name: "history is a rooted first-parent chain, oldest first",
    // The verb whose absence started this. Beyond being present it must report a chain a fork point can be
    // computed from: exactly one root, every `previous` resolving inside the chain, and the last row the head.
    async run(subject) {
      const s = subject as unknown as EndpointSubject;
      const { projectId, version } = await seed(s);
      const pkg = retitle("orig", "second", "second");
      const receipt = await call<{ version: string }>(
        s, "commit", projectId, branchOf(s), version, pkg, pkg.logMessage,
      );
      const chain = await call<VersionLinkish[]>(s, "history", projectId, branchOf(s));

      assertTrue(chain.length >= 2, "a shared-then-committed project has at least two versions");
      assertEqual(chain[chain.length - 1]?.id, receipt.version, "history must be oldest-first, ending at the head");
      assertEqual(chain.filter((v) => v.previous == null).length, 1, "exactly one version may have no parent");
      const ids = new Set(chain.map((v) => v.id));
      const dangling = chain.filter((v) => v.previous != null && !ids.has(v.previous));
      assertEqual(dangling.map((v) => v.id), [], "every previous must resolve within the chain");
    },
  },
];
