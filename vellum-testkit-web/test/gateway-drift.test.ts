import { describe, expect, it } from "vitest";
import { RepositoryGateway, AclGateway, HistoryGateway, VellumTransport, DEFAULT_BRANCH } from "@vellum/client";
import type { VersionSummary } from "@vellum/client";
import { GATEWAY_CONTRACT, type ContractCheck } from "../src/contract.js";
import { MemoryVellumServer, type ShareMetadata } from "../src/memory-server.js";
import { vellumServerFetch, type Route } from "../src/http.js";
import { CONTRACT_PROJECT } from "./support.js";

/**
 * **The self-test for the gateway contract** — the third of these, and the one whose faults were not invented.
 *
 * Every fault below is something the in-memory double *actually did* before the contract existed: `branches`
 * answered from a literal, `contentType` and `metamodel` answered null whatever `share` recorded, a head lookup
 * ignored the branch it was given. They were not caught because nothing compared the double to a server, which is
 * the whole reason a green run needs a companion that has been watched to fail.
 *
 * The implementation under test in the fake binding is the **double**, not the client — the same three gateway
 * classes run in both bindings — so a fault is a `MemoryVellumServer` subclass, reached through its public surface.
 */

let projects = 0;

/** Runs one named gateway check against a server, and returns the error it threw (or null). */
async function runCheck(name: string, server: MemoryVellumServer, faultyRoutes: Route[] = []): Promise<Error | null> {
  const check = GATEWAY_CONTRACT.find((c) => c.name === name);
  if (!check) throw new Error(`no gateway contract check named "${name}"`);
  const transport = new VellumTransport({
    baseUrl: "http://testkit",
    fetch: vellumServerFetch(server, faultyRoutes).fetch,
  });
  const loosely = (o: object) => o as unknown as Record<string, (...a: never[]) => unknown>;
  const subject = {
    projects: loosely(new RepositoryGateway(transport)),
    acl: loosely(new AclGateway(transport)),
    versions: loosely(new HistoryGateway(transport)),
    self: "testkit",
    otherUser: "someone-else",
    async share(options?: ShareMetadata) {
      const projectId = `gateway-drift-${projects++}`;
      const { version } = await server.share(projectId, CONTRACT_PROJECT(), log("init"), options ?? {});
      return { projectId, version };
    },
    async branch(projectId: string, name: string, from: string) {
      await server.createBranch(projectId, name, from);
    },
    async commit(projectId: string, base: string, message: string) {
      const receipt = await server.commit(
        projectId, DEFAULT_BRANCH, base,
        { operations: [edit(message)], logMessage: log(message) }, log(message),
      );
      return receipt.version;
    },
  };
  try {
    await check.run(subject as unknown as Parameters<typeof check.run>[0]);
    return null;
  } catch (err) {
    return err as Error;
  }
}

const log = (message: string) => ({ author: "testkit", timestamp: null, message });
const edit = (to: string) => ({
  op: "attribute", element: "book", feature: "title",
  oldValue: { k: "s", v: "orig" }, newValue: { k: "s", v: to },
});

describe("the gateway contract fails a double that deserves to fail it", () => {
  it("catches branches answered from a literal instead of from the project", async () => {
    // Verbatim what the double did: `{ branches: [DEFAULT_BRANCH] }`, for every project. It is right for the only
    // shape most tests build — a freshly shared project — and wrong the moment anything forks.
    class BranchesFromALiteral extends MemoryVellumServer {
      override branchList(): Array<{ name: string; head: string }> {
        return [{ name: DEFAULT_BRANCH, head: "whatever" }];
      }
    }

    const failure = await runCheck(
      "branches lists every branch the project has, not just the default one",
      new BranchesFromALiteral(),
    );

    expect(failure, "a hardcoded branch list must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/both branches, once a second one exists/);
  });

  it("catches a head lookup that ignores the branch it was given", async () => {
    // Also what the double did. Invisible until a project has two branches whose heads differ, which is why the
    // check forks one and parks it.
    class HeadIgnoresBranch extends MemoryVellumServer {
      override head(projectId: string): string {
        return super.head(projectId, DEFAULT_BRANCH);
      }
    }

    const failure = await runCheck("headOf reports the shared version, and follows a commit", new HeadIgnoresBranch());

    expect(failure, "a head lookup that ignores its branch must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/the head of a named branch/);
  });

  it("catches metadata reads that answer null whatever share recorded", async () => {
    // The third of the original three. A test asserting "this project has no metamodel" passed against a project
    // that had one, so the assertion was true of the fixture and false of everything else.
    class MetadataAlwaysNull extends MemoryVellumServer {
      override metamodelOf(): string | null {
        return null;
      }
      override contentTypeOf(): string | null {
        return null;
      }
    }

    const failure = await runCheck(
      "contentType and metamodel are null unless share recorded them",
      new MetadataAlwaysNull(),
    );

    expect(failure, "metadata reads that always answer null must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/share must record the content-type it was given/);
  });

  it("catches history returned newest-first", async () => {
    // The ordering `HistoryGateway`'s own doc comment claimed. Every row is present and correct; only the order is
    // reversed, so any check that merely counted rows or looked one up by id would pass.
    class NewestFirst extends MemoryVellumServer {
      override historyRows(projectId: string, branch?: string): VersionSummary[] {
        return super.historyRows(projectId, branch).reverse();
      }
    }

    const failure = await runCheck("history is oldest-first and ends at the head", new NewestFirst());

    expect(failure, "a reversed history must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/oldest-first, ending at the head/);
  });

  it("catches a tag that lands in the map but not on the version's row", async () => {
    // Two projections of one fact. A release marker that shows in the tag list and not on the history row (or the
    // reverse) is the confusing result, and only a check reading both notices.
    class TagsMissingFromRows extends MemoryVellumServer {
      override historyRows(projectId: string, branch?: string): VersionSummary[] {
        return super.historyRows(projectId, branch).map((row) => ({ ...row, tags: [] }));
      }
    }

    const failure = await runCheck(
      "tagging a version records name to version, and shows on that version's row",
      new TagsMissingFromRows(),
    );

    expect(failure, "a tag missing from its row must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/the tagged version's row carries the name/);
  });

  it("catches a delete that accepts any confirmation", async () => {
    // The confirmation is the entire safety property. A double that ignores it lets a UI's "are you sure" flow be
    // tested green while the real server would refuse — or, worse, teaches the UI that it need not send one.
    class DeleteAcceptsAnything extends MemoryVellumServer {
      override deleteProject(projectId: string): void {
        super.deleteProject(projectId, projectId);
      }
    }

    const failure = await runCheck(
      "deleting a project requires the project id as confirmation, and removes it",
      new DeleteAcceptsAnything(),
    );

    expect(failure, "a delete that ignores its confirmation must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/a wrong confirmation must not delete a project/);
  });

  it("catches an ACL that reports a revoke it did not perform", async () => {
    // The last-admin invariant, absent — modelled at the route rather than in the server, because the server's own
    // mutators enforce it and reaching around them from outside would take more contrivance than the fault is
    // worth. From the client's side the two are indistinguishable anyway: a server with no guard and a server that
    // answers `{revoked: true}` without doing anything both leave a project nobody can administer.
    const alwaysRevokes: Route = (call) =>
      call.method === "DELETE" && /^\/projects\/[^/]+\/acl\/[^/]+$/.test(call.path)
        ? { json: { revoked: true } }
        : undefined;

    const failure = await runCheck("the last ADMIN can be neither revoked nor demoted", new MemoryVellumServer(), [
      alwaysRevokes,
    ]);

    expect(failure, "a revoke of the last admin that reports success must not pass").not.toBeNull();
    expect(failure!.message).toMatch(/revoking the only ADMIN must be refused: nothing was thrown/);
  });

  it("the unmodified double passes every check it was just shown to be able to fail", async () => {
    expect(GATEWAY_CONTRACT.length, "the gateway contract has been shortened").toBeGreaterThanOrEqual(15);
    for (const check of GATEWAY_CONTRACT satisfies ContractCheck[]) {
      expect(await runCheck(check.name, new MemoryVellumServer()), `a correct double should pass "${check.name}"`)
        .toBeNull();
    }
  });
});
