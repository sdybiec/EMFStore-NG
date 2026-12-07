import { connectMergeCoreWorker, workspaceFacade, VellumClient } from "../dist/index.js";

/**
 * The browser side of the project-settings exercise (docs/design/reserved-settings-model.md): the transpiled engine in
 * a real Web Worker over real OPFS + IndexedDB, against the real Vellum server, on projects that carry the reserved
 * settings model. Each scenario gets its own project, so none can disturb another, and returns raw observations for
 * the runner to assert.
 *
 * What only a browser run can show: that the merge rules the `Merger` gained reach the browser through the transpiled
 * bundle, and that the server's two settings rules hold against the browser's own wire client. The scenarios:
 *
 *   conflict  - a conflict on the settings themselves is settled by no named policy, in update, resolve or
 *               commitWithRebase; the workspace is left as it was; and revert is the only way out the browser has
 *   control   - the same shape of conflict on a domain attribute, in a project without settings, settles as before
 *   join      - a committed join decides a domain conflict ahead of the policy the browser passed
 *   key       - a committed key raises the conflict two adds of one isbn would otherwise not
 *   unpushed  - a settings edit the browser has not pushed does not decide its own sync
 *   acl       - the server refuses a writer's settings push whole, takes the writer's domain push, and refuses an
 *               admin's push that would leave two rules for one feature
 */

type Value = { k: string; v: unknown };
const s = (v: string): Value => ({ k: "s", v });
const i = (v: number): Value => ({ k: "i", v });

function el(id: string, type: string, attributes: Record<string, Value>, references: Record<string, string[]> = {}) {
  return { id, type, attributes, references, maps: {}, featureMaps: {}, multiAttributes: {} };
}
const attr = (element: string, feature: string, oldValue: Value | null, newValue: Value | null) => ({
  op: "attribute", element, feature, oldValue, newValue,
});
const addTo = (element: string, feature: string, index: number, value: string) => ({
  op: "multiRef", element, feature, bidirectional: false, opposite: null, isAdd: true, index, values: [value], unique: true,
});
const create = (element: ReturnType<typeof el>) => ({ op: "createDelete", isDelete: false, elements: [element] });
const composite = (subOperations: unknown[]) => ({ op: "composite", representative: null, label: null, subOperations });
/** A book created and added to the shelf's `feature` list, as one composite, the way a client records it. */
const addBook = (id: string, feature: string, key: string, value: string) =>
  composite([create(el(id, "Book", { [key]: s(value) })), addTo("shelf", feature, 0, id)]);

const ROOT = "settings:root";
const PRIORITY_RULE = "settings:rule:priority";
const BOOKS_RULE = "settings:rule:books";

/** A shelf and a book (priority 1), plus, when asked, a settings root holding the given rules. */
function base(rules: ReturnType<typeof el>[] | null) {
  const elements: unknown[] = [el("shelf", "Shelf", { name: s("Fiction") }), el("book", "Book", { priority: i(1) })];
  if (rules) {
    elements.push(el(ROOT, "ProjectSettings", { schemaVersion: s("1.0.0") }, { rules: rules.map((r) => r.id) }));
    elements.push(...rules);
  }
  return { elements };
}
const priorityJoin = (join: string) => el(PRIORITY_RULE, "FeatureRule", { feature: s("priority"), join: s(join) });
const booksKeyedByIsbn = () => el(BOOKS_RULE, "FeatureRule", { feature: s("books"), key: s("isbn") });

interface Config {
  serverUrl: string;
  workerUrl: string;
  bundleScripts: string[];
  branch: string;
}

function attribute(project: any, id: string, feature: string): unknown {
  const element = (project?.elements ?? []).find((e: any) => e.id === id);
  return element?.attributes?.[feature]?.v ?? null;
}

async function failure(work: () => Promise<unknown>): Promise<{ name: string; message: string } | null> {
  try {
    await work();
    return null;
  } catch (e: any) {
    return { name: e?.constructor?.name ?? "Error", message: String(e?.message ?? e) };
  }
}

(window as unknown as { projectSettings: (cfg: Config) => Promise<unknown> }).projectSettings = async (cfg) => {
  const admin = VellumClient.open(cfg.serverUrl);
  const session = await admin.login("e2e", "e2epass");
  const log = (message: string) => ({ author: "e2e", timestamp: null, message });

  /** Shares a project and opens a browser workspace on it, checked out from the live server. */
  async function project(id: string, initial: unknown) {
    await admin.endpoint.share(id, initial, log("init"));
    const worker = new Worker(cfg.workerUrl);
    const ws = workspaceFacade(await connectMergeCoreWorker(worker, {
      bundleScripts: cfg.bundleScripts, projectId: id, baseUrl: cfg.serverUrl, sessionId: session, branch: cfg.branch,
    }));
    await ws.checkout();
    return { ws, worker };
  }
  /** Someone else's push: one operation, built against the server's head, committed by the admin. */
  async function elsewhere(id: string, op: unknown) {
    const head = await admin.endpoint.checkout(id, cfg.branch);
    return admin.endpoint.commit(id, cfg.branch, head.version, { operations: [op], logMessage: log("elsewhere") },
      log("elsewhere"));
  }
  const serverState = async (id: string) => (await admin.endpoint.checkout(id, cfg.branch)).project;

  // conflict: both sides change the priority rule's join; no named policy may settle it.
  const conflict: Record<string, unknown> = {};
  {
    const { ws, worker } = await project("ps-conflict", base([priorityJoin("MAX")]));
    conflict.baseBefore = await ws.baseVersion();
    await ws.edit([attr(PRIORITY_RULE, "join", s("MAX"), s("MIN"))]);
    await elsewhere("ps-conflict", attr(PRIORITY_RULE, "join", s("MAX"), s("AND")));
    conflict.update = await ws.update("PreferLocal");
    conflict.inbox = await ws.conflicts();
    conflict.joinAfterUpdate = attribute(await ws.project(), PRIORITY_RULE, "join");
    conflict.baseAfterUpdate = await ws.baseVersion();
    conflict.resolve = await ws.resolve("PreferIncoming");
    conflict.joinAfterResolve = attribute(await ws.project(), PRIORITY_RULE, "join");
    conflict.rebase = await ws.commitWithRebase("push my join", "PreferLocal");
    conflict.serverJoin = attribute(await serverState("ps-conflict"), PRIORITY_RULE, "join");
    conflict.pendingBeforeRevert = (await ws.pending()).length;
    await ws.revert();
    conflict.afterRevert = await ws.update("PreferLocal");
    conflict.joinAfterRevert = attribute(await ws.project(), PRIORITY_RULE, "join");
    worker.terminate();
  }

  // control: the same shape on a domain attribute, in a project without settings, is settled by the policy.
  const control: Record<string, unknown> = {};
  {
    const { ws, worker } = await project("ps-control", base(null));
    await ws.edit([attr("book", "priority", i(1), i(5))]);
    await elsewhere("ps-control", attr("book", "priority", i(1), i(9)));
    control.update = await ws.update("PreferLocal");
    control.priority = attribute(await ws.project(), "book", "priority");
    control.keyedUpdate = await (async () => {
      await ws.edit([addBook("b1", "books", "isbn", "978-X")]);
      await elsewhere("ps-control", addBook("b2", "books", "isbn", "978-X"));
      return ws.update("AbortOnHardConflict");
    })();
    worker.terminate();
  }

  // join: the committed MAX decides the domain conflict, not the PreferLocal the browser passed.
  const join: Record<string, unknown> = {};
  {
    const { ws, worker } = await project("ps-join", base([priorityJoin("MAX")]));
    await ws.edit([attr("book", "priority", i(1), i(5))]);
    await elsewhere("ps-join", attr("book", "priority", i(1), i(9)));
    join.update = await ws.update("PreferLocal");
    join.priority = attribute(await ws.project(), "book", "priority");
    worker.terminate();
  }

  // key: two different books with one isbn is a hard conflict once the project keys books by isbn.
  const key: Record<string, unknown> = {};
  {
    const { ws, worker } = await project("ps-key", base([booksKeyedByIsbn()]));
    await ws.edit([addBook("b1", "books", "isbn", "978-X")]);
    await elsewhere("ps-key", addBook("b2", "books", "isbn", "978-X"));
    key.update = await ws.update("AbortOnHardConflict");
    key.inbox = await ws.conflicts();
    worker.terminate();
  }

  // unpushed: the browser loosens MAX to MIN locally and does not push it. Its own sync still uses MAX.
  const unpushed: Record<string, unknown> = {};
  {
    const { ws, worker } = await project("ps-unpushed", base([priorityJoin("MAX")]));
    await ws.edit([attr(PRIORITY_RULE, "join", s("MAX"), s("MIN")), attr("book", "priority", i(1), i(9))]);
    await elsewhere("ps-unpushed", attr("book", "priority", i(1), i(5)));
    unpushed.update = await ws.update("PreferIncoming");
    unpushed.priority = attribute(await ws.project(), "book", "priority");
    unpushed.localJoin = attribute(await ws.project(), PRIORITY_RULE, "join");
    worker.terminate();
  }

  // acl: bob may write the project but is no admin of it.
  const acl: Record<string, unknown> = {};
  {
    await admin.endpoint.share("ps-acl", base([priorityJoin("MAX")]), log("init"));
    await admin.acl.grant("ps-acl", "bob", "WRITER");
    const bob = VellumClient.open(cfg.serverUrl);
    await bob.login("bob", "bobpass");
    const bobCommit = async (op: unknown) => {
      const head = await bob.endpoint.checkout("ps-acl", cfg.branch);
      const bobLog = { author: "bob", timestamp: null, message: "bob" };
      return bob.endpoint.commit("ps-acl", cfg.branch, head.version, { operations: [op], logMessage: bobLog }, bobLog);
    };
    const headBefore = await admin.endpoint.headOf("ps-acl", cfg.branch);
    acl.writerSettings = await failure(() => bobCommit(attr(PRIORITY_RULE, "join", s("MAX"), s("MIN"))));
    acl.writerMixed = await failure(() => bobCommit(composite([
      attr("book", "priority", i(1), i(2)), attr(PRIORITY_RULE, "join", s("MAX"), s("MIN"))])));
    acl.headUnmoved = (await admin.endpoint.headOf("ps-acl", cfg.branch)) === headBefore;
    acl.writerDomain = await failure(() => bobCommit(attr("book", "priority", i(1), i(3))));
    acl.adminDuplicate = await failure(() => elsewhere("ps-acl", composite([
      create(el("settings:rule:priority-again", "FeatureRule", { feature: s("priority"), order: s("IGNORE") })),
      addTo(ROOT, "rules", 1, "settings:rule:priority-again")])));
    acl.adminSettings = await failure(() => elsewhere("ps-acl", attr(PRIORITY_RULE, "join", s("MAX"), s("MIN"))));
    acl.serverJoin = attribute(await serverState("ps-acl"), PRIORITY_RULE, "join");
  }

  return { conflict, control, join, key, unpushed, acl };
};
