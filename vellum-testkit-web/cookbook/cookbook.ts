/**
 * The testkit's half of the web cookbook. The `#region test-workspace` body is quoted verbatim into
 * `docs/vellum-web-cookbook.md`; `test/cookbook.test.ts` drives it, and the drift guard in
 * `vellum-client-web/test/cookbook.test.ts` asserts the doc still matches this source.
 */
import { attribute, edit, openTestWorkspace, project } from "../src/index.js";

// ---- recipe 8 · Test an offline feature without a server ---------------------------------------------------------

/** Returns what the assertions in the recipe found, so the test can check the recipe actually proved something. */
export async function testOfflineEditing() {
  // #region test-workspace
  // A real WorkspaceFacade over the real host and stores — only the engine and the network are in-memory.
  const ws = await openTestWorkspace({ initial: project({ book: { title: "orig", pages: "100" } }) });

  // Edit offline. `edit()` reads the current value so the change package carries a faithful `oldValue`.
  await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "my title")]);

  // Someone else commits while we were offline — this is how a test creates an incoming change at all.
  ws.server.commitAs(ws.projectId, [edit(ws.server.state(ws.projectId), "book", "pages", "200")]);

  // Push. Our base is stale, so this rides a real 409 → reconcile → retry inside `commitWithRebase`.
  const outcome = await ws.facade.commitWithRebase("my edit");

  const committed = ws.server.state(ws.projectId);
  const landed = {
    phase: outcome.phase, // "commit"
    title: attribute(committed, "book", "title"), // "my title" — ours survived the rebase
    pages: attribute(committed, "book", "pages"), // "200" — so did theirs
    stillPending: await ws.facade.hasPending(), // false
  };

  // Uncommitted work survives a reload, because the pending log and snapshot are the real ones.
  await ws.facade.edit([edit(await ws.facade.project(), "book", "title", "not yet pushed")]);
  const reloaded = await ws.reopen();
  const recovered = attribute(await reloaded.facade.project(), "book", "title"); // "not yet pushed"
  // #endregion test-workspace

  return { ...landed, recovered };
}
