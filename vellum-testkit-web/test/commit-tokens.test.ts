import { describe, expect, it } from "vitest";
import { MemoryVellumServer, attribute, edit, openTestWorkspace, project } from "../src/index.js";

/**
 * The default idempotency tokens are unique across workspaces and reloads. They were minted by a counter per
 * workspace, each starting at `token-1`, so the server took a second workspace's commit — or a reloaded workspace's
 * next one — for a retry of the first, answered with the old receipt, and the edit was lost while the app was told
 * `COMMITTED`. Found when the real engine made a two-user scenario worth writing (design ledger, 2026-12-11).
 */
describe("the default commit tokens", () => {
  it("let two workspaces on one server both commit", async () => {
    const server = new MemoryVellumServer();
    server.seedProject("proj", project({ a: { t: "0" }, b: { t: "0" } }));
    const ada = await openTestWorkspace({ server });
    const bob = await openTestWorkspace({ server });
    await ada.facade.edit([edit(await ada.facade.project(), "a", "t", "ada")]);
    await bob.facade.edit([edit(await bob.facade.project(), "b", "t", "bob")]);
    await ada.facade.commitWithRebase("ada");
    await bob.facade.commitWithRebase("bob");
    expect(server.commits).toHaveLength(2);
    expect(attribute(server.state("proj"), "a", "t")).toBe("ada");
    expect(attribute(server.state("proj"), "b", "t")).toBe("bob");
  });

  it("let a reloaded workspace commit again", async () => {
    const ws = await openTestWorkspace({ initial: project({ a: { t: "0" } }) });
    await ws.facade.edit([edit(await ws.facade.project(), "a", "t", "1")]);
    await ws.facade.commit("one");
    const again = await ws.reopen();
    await again.facade.edit([edit(await again.facade.project(), "a", "t", "2")]);
    await again.facade.commit("two");
    expect(ws.server.commits).toHaveLength(2);
    expect(attribute(ws.server.state(ws.projectId), "a", "t")).toBe("2");
  });
});
