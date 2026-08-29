import { VellumTransport, transportBlobs } from "../dist/index.js";
import { BLOB_CONTRACT } from "../../vellum-testkit-web/dist/index.js";

/**
 * The live binding of the blob conformance contract: the production `transportBlobs` over `fetch`, against a real
 * Vellum server serving `POST /blobs` and `GET /blobs/{hash}`.
 *
 * The other binding holds `MemoryBlobStore` to the same list under vitest. Two implementations of one seam, which
 * is what makes the checks about content addressing mean anything: the fake computes the hash with the browser's
 * own `sha256Hex`, and the live server computes it independently in Java — so "the hash the server files content
 * under is the one the client computed" is a real agreement between two digests rather than a tautology.
 *
 * It runs in a browser rather than in Node because `sha256Hex` uses `crypto.subtle`, which is only exposed in a
 * secure context — the harness's `http://127.0.0.1` origin qualifies.
 */
(window as unknown as { runBlobContract: (o: string) => Promise<unknown> }).runBlobContract = async (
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

  const results: Array<{ name: string; ok: boolean; ms?: number; error?: string }> = [];
  for (const check of BLOB_CONTRACT) {
    const started = Date.now();
    try {
      await check.run({ blobs: transportBlobs(transport) } as never);
      results.push({ name: check.name, ok: true, ms: Date.now() - started });
    } catch (e) {
      results.push({
        name: check.name, ok: false, ms: Date.now() - started,
        error: e instanceof Error ? e.message : String(e),
      });
    }
  }
  return { expected: BLOB_CONTRACT.length, results };
};
