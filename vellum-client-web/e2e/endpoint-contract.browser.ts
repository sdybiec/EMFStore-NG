import { VellumTransport, RepositoryEndpoint, AclGateway } from "../dist/index.js";
import { ENDPOINT_CONTRACT } from "../../vellum-testkit-web/dist/index.js";

/**
 * The live binding of the sync-endpoint conformance contract: the production `RepositoryEndpoint`, over `fetch`,
 * against a real Vellum server. The fake binding runs under vitest in `vellum-testkit-web`; both drive the same
 * `ENDPOINT_CONTRACT` list, which is the only arrangement that can catch the two disagreeing.
 *
 * Two logged-in users, not one. Half the contract is about what happens when someone else got there first — a `sync`
 * lock is exclusive *to an owner*, and the server derives that owner from the authenticated session — so a single
 * session cannot reach the refusal at all. `ada` is the second client; the first grants it `WRITER` on every project
 * the contract shares, through the `admit` hook, because the server's lock and commit routes are both WRITE-gated.
 */
async function sessionFor(origin: string, username: string, password: string): Promise<VellumTransport> {
  const login = await fetch(origin + "/login", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ username, password }),
  });
  if (!login.ok) throw new Error(`login as ${username} failed: HTTP ${login.status}`);
  const { sessionId } = await login.json();
  const transport = new VellumTransport({ baseUrl: origin });
  transport.setSession(sessionId);
  return transport;
}

/** The contract's loose typing: a bag of verbs, so a binding need not import the production interface. */
const loosely = (o: object) => o as unknown as Record<string, (...args: never[]) => unknown>;

(window as unknown as { runEndpointContract: (o: string) => Promise<unknown> }).runEndpointContract = async (
  origin: string,
) => {
  const mine = await sessionFor(origin, "e2e", "e2epass");
  const theirs = await sessionFor(origin, "ada", "adapass");
  const acl = new AclGateway(mine);

  let n = 0;
  const results: Array<{ name: string; ok: boolean; ms?: number; error?: string }> = [];
  for (const check of ENDPOINT_CONTRACT) {
    const started = Date.now();
    try {
      await check.run({
        endpoint: loosely(new RepositoryEndpoint(mine)),
        contender: loosely(new RepositoryEndpoint(theirs)),
        freshProjectId: () => `endpoint-contract-${Date.now()}-${n++}`,
        // The live server's half of what the fake gets for free: `ada` can only contend for a project it may write.
        admit: (projectId: string) => acl.grant(projectId, "ada", "WRITER"),
      } as never);
      results.push({ name: check.name, ok: true, ms: Date.now() - started });
    } catch (e) {
      results.push({ name: check.name, ok: false, ms: Date.now() - started, error: e instanceof Error ? e.message : String(e) });
    }
  }
  return { expected: ENDPOINT_CONTRACT.length, results };
};
