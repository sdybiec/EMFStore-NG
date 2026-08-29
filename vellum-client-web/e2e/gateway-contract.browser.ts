import { VellumTransport, RepositoryEndpoint, RepositoryGateway, AclGateway, HistoryGateway, MetamodelGateway }
  from "../dist/index.js";
import { GATEWAY_CONTRACT } from "../../vellum-testkit-web/dist/index.js";

/**
 * The live binding of the gateway conformance contract: the production `RepositoryGateway` / `AclGateway` /
 * `HistoryGateway` over `fetch`, against a real Vellum server.
 *
 * The other binding runs the *same three classes* over the testkit's in-memory `vellumServerFetch`. That is the
 * point: the client is identical in both, so a disagreement is the double disagreeing with the server it stands in
 * for — the thing no amount of `mockFetch` unit testing can notice, because a canned reply agrees with whoever
 * wrote it.
 *
 * `ada` exists only to be granted and revoked; the checks never authenticate as it.
 */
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

const log = (message: string) => ({ author: "e2e", timestamp: null, message });
const edit = (to: string) => ({
  op: "attribute",
  element: "book",
  feature: "title",
  oldValue: { k: "s", v: "orig" },
  newValue: { k: "s", v: to },
});
const loosely = (o: object) => o as unknown as Record<string, (...args: never[]) => unknown>;

(window as unknown as { runGatewayContract: (o: string) => Promise<unknown> }).runGatewayContract = async (
  origin: string,
) => {
  const login = await fetch(origin + "/login", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ username: "e2e", password: "e2epass" }),
  });
  if (!login.ok) throw new Error(`login failed: HTTP ${login.status}`);
  const { sessionId } = await login.json();
  const transport = new VellumTransport({ baseUrl: origin });
  transport.setSession(sessionId);
  const endpoint = new RepositoryEndpoint(transport);

  let n = 0;
  const results: Array<{ name: string; ok: boolean; ms?: number; error?: string }> = [];
  for (const check of GATEWAY_CONTRACT) {
    const started = Date.now();
    try {
      await check.run({
        projects: loosely(new RepositoryGateway(transport)),
        acl: loosely(new AclGateway(transport)),
        versions: loosely(new HistoryGateway(transport)),
        schemas: loosely(new MetamodelGateway(transport)),
        self: "e2e",
        otherUser: "ada",
        // The catalog is server-wide, so unlike a project it survives between checks *and between runs* against a
        // server that is not torn down. A timestamped nsURI is what keeps a re-run from reading its own leftovers.
        freshNsUri: () => `http://example.org/contract/${Date.now()}-${n++}`,
        async share(options?: { metamodel?: string; contentType?: string }) {
          const projectId = `gateway-contract-${Date.now()}-${n++}`;
          const receipt = await endpoint.share(projectId, BASE, log("init"), options ?? {});
          return { projectId, version: receipt.version };
        },
        async branch(projectId: string, name: string, from: string) {
          await endpoint.createBranch(projectId, name, from);
        },
        async commit(projectId: string, base: string, message: string) {
          const receipt = await endpoint.commit(
            projectId,
            "trunk",
            base,
            { operations: [edit(message)], logMessage: log(message) },
            log(message),
          );
          return receipt.version;
        },
      } as never);
      results.push({ name: check.name, ok: true, ms: Date.now() - started });
    } catch (e) {
      results.push({
        name: check.name,
        ok: false,
        ms: Date.now() - started,
        error: e instanceof Error ? e.message : String(e),
      });
    }
  }
  return { expected: GATEWAY_CONTRACT.length, results };
};
