import { VellumTransport, RepositoryEndpoint } from "../dist/index.js";
import { ENDPOINT_CONTRACT } from "../../vellum-testkit-web/dist/index.js";

/**
 * The live binding of the sync-endpoint conformance contract: the production `RepositoryEndpoint`, over `fetch`,
 * against a real Vellum server. The fake binding runs under vitest in `vellum-testkit-web`; both drive the same
 * `ENDPOINT_CONTRACT` list, which is the only arrangement that can catch the two disagreeing.
 */
(window as unknown as { runEndpointContract: (o: string) => Promise<unknown> }).runEndpointContract = async (
  origin: string,
) => {
  const login = await fetch(origin + "/login", {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ username: "e2e", password: "e2epass" }),
  });
  const { sessionId } = await login.json();
  const transport = new VellumTransport({ baseUrl: origin });
  transport.setSession(sessionId);
  const endpoint = new RepositoryEndpoint(transport);

  let n = 0;
  const results: Array<{ name: string; ok: boolean; error?: string }> = [];
  for (const check of ENDPOINT_CONTRACT) {
    try {
      await check.run({
        endpoint: endpoint as unknown as Record<string, (...args: never[]) => unknown>,
        freshProjectId: () => `endpoint-contract-${Date.now()}-${n++}`,
      } as never);
      results.push({ name: check.name, ok: true });
    } catch (e) {
      results.push({ name: check.name, ok: false, error: e instanceof Error ? e.message : String(e) });
    }
  }
  return results;
};
