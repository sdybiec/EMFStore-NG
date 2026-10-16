import { describe, expect, it } from "vitest";
import { RepositoryEndpoint, wouldBeAccepted, wouldBeFlagged } from "../src/endpoint.js";
import { VellumTransport } from "../src/transport.js";
import {
  ConflictError,
  ForbiddenError,
  LockUnavailableError,
  PayloadTooLargeError,
  ValidationError,
} from "../src/errors.js";
import { fixedCorrelation, mockFetch, streamingFetch } from "./support.js";

const BASE = "https://vellum.example";

function endpoint(mf: ReturnType<typeof mockFetch>): RepositoryEndpoint {
  return new RepositoryEndpoint(new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation }));
}

/** The same, over a {@link streamingFetch} — which answers with a real chunked body rather than one canned string. */
function endpointOver(mf: ReturnType<typeof streamingFetch>): RepositoryEndpoint {
  return new RepositoryEndpoint(new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation }));
}

describe("RepositoryEndpoint", () => {
  it("commits with expectedBase/changePackage/log and returns the receipt", async () => {
    const mf = mockFetch({ json: { version: "v5", branch: "main", sequence: 4 } });
    const receipt = await endpoint(mf).commit("p", "main", "v4", { ops: [1, 2] }, { author: "a" });
    expect(mf.last().method).toBe("POST");
    expect(mf.last().url).toBe(`${BASE}/projects/p/commit?branch=main`);
    expect(mf.last().body).toEqual({ expectedBase: "v4", changePackage: { ops: [1, 2] }, log: { author: "a" } });
    expect(mf.last().headers["X-Idempotency-Key"]).toBeUndefined();
    expect(receipt).toEqual({ version: "v5", branch: "main", sequence: 4 });
  });

  it("asks whether a commit would be accepted, and reads all three fields of the verdict", async () => {
    const mf = mockFetch({
      json: {
        governed: true,
        enforced: true,
        violations: [{ code: "type-mismatch", element: "book", feature: "pages", message: "expected Integer" }],
      },
    });
    const verdict = await endpoint(mf).validate("p", "main", "v4", { ops: [1] });
    expect(mf.last().method).toBe("POST");
    expect(mf.last().url).toBe(`${BASE}/projects/p/validate?branch=main`);
    expect(mf.last().body).toEqual({ expectedBase: "v4", changePackage: { ops: [1] } });
    expect(verdict.governed).toBe(true);
    expect(verdict.enforced).toBe(true);
    expect(verdict.violations).toHaveLength(1);
    // The feature, not just the message: a client that cannot find out WHICH feature is wrong cannot put the
    // message on the field the user is editing, which is the whole reason for asking before the commit.
    expect(verdict.violations[0]!.feature).toBe("pages");
    expect(wouldBeAccepted(verdict)).toBe(false);
    expect(wouldBeFlagged(verdict)).toBe(false);
  });

  it("distinguishes 'nothing governs this' from 'this is clean'", async () => {
    const ungoverned = mockFetch({ json: { governed: false, enforced: false, violations: [] } });
    const nothingChecked = await endpoint(ungoverned).validate("p", "main", "v4", {});
    expect(nothingChecked.governed).toBe(false);
    expect(wouldBeAccepted(nothingChecked)).toBe(true);

    const clean = mockFetch({ json: { governed: true, enforced: true, violations: [] } });
    const checked = await endpoint(clean).validate("p", "main", "v4", {});
    expect(checked.governed).toBe(true);
    expect(wouldBeAccepted(checked)).toBe(true);
    // Both verdicts accept, and only `governed` says whether anybody looked. A client that collapses them
    // treats "no validator" as "validated".
    expect(nothingChecked.violations).toEqual(checked.violations);
  });

  it("reads a flagged verdict as accepted-and-recorded rather than as clean", async () => {
    const mf = mockFetch({
      json: {
        governed: true,
        enforced: false,
        violations: [{ code: "multiplicity", element: "book", feature: null, message: "required" }],
      },
    });
    const verdict = await endpoint(mf).validate("p", "main", "v4", {});
    expect(wouldBeAccepted(verdict)).toBe(true);
    expect(wouldBeFlagged(verdict)).toBe(true);
    expect(verdict.violations[0]!.feature).toBeNull();
  });

  it("treats missing verdict fields as the cautious reading rather than as true", async () => {
    // An older server, or a proxy that dropped the body: absent must not read as "governed and clean".
    const mf = mockFetch({ json: {} });
    const verdict = await endpoint(mf).validate("p", "main", "v4", {});
    expect(verdict.governed).toBe(false);
    expect(verdict.enforced).toBe(false);
    expect(verdict.violations).toEqual([]);
  });

  it("carries the idempotency token on a commit when given", async () => {
    const mf = mockFetch({ json: { version: "v5", branch: "main", sequence: 4 } });
    await endpoint(mf).commit("p", "main", "v4", {}, {}, { idempotencyKey: "tok-9" });
    expect(mf.last().headers["X-Idempotency-Key"]).toBe("tok-9");
  });

  it("keeps a small change package on the buffered path", async () => {
    const mf = mockFetch({ json: { version: "v5", branch: "main", sequence: 4 } });
    await endpoint(mf).commit("p", "main", "v4", { operations: [{ t: 1 }, { t: 2 }] }, { author: "a" });
    expect(mf.last().url).toBe(`${BASE}/projects/p/commit?branch=main`);
  });

  it("auto-routes a large change package to the NDJSON commit-stream endpoint", async () => {
    const mf = mockFetch({ json: { version: "v9", branch: "main", sequence: 8 } });
    const operations = Array.from({ length: 3 }, (_, i) => ({ t: i }));
    const receipt = await endpoint(mf).commit(
      "p",
      "main",
      "v4",
      { operations, logMessage: { author: "a" } },
      { author: "a" },
      { streamThreshold: 3, idempotencyKey: "tok-1" },
    );
    const call = mf.last();
    expect(call.method).toBe("POST");
    expect(call.url).toBe(`${BASE}/projects/p/commit-stream?branch=main`);
    expect(call.headers["Content-Type"]).toBe("application/x-ndjson");
    expect(call.headers["X-Idempotency-Key"]).toBe("tok-1");
    // NDJSON: a header line, then one operation per line, trailing newline.
    expect(call.rawBody).toBe(
      [
        JSON.stringify({ expectedBase: "v4", log: { author: "a" } }),
        JSON.stringify({ t: 0 }),
        JSON.stringify({ t: 1 }),
        JSON.stringify({ t: 2 }),
      ].join("\n") + "\n",
    );
    expect(receipt).toEqual({ version: "v9", branch: "main", sequence: 8 });
  });

  it("forces the stream path regardless of size, and never streams a package with no operations array", async () => {
    const mf = mockFetch({ json: { version: "v2", branch: "main", sequence: 1 } });
    await endpoint(mf).commit("p", "main", "v1", { operations: [{ t: 0 }] }, { author: "a" }, { forceStream: true });
    expect(mf.last().url).toBe(`${BASE}/projects/p/commit-stream?branch=main`);

    // A very large threshold and an opaque package (no operations array) stay buffered.
    await endpoint(mf).commit("p", "main", "v1", { blob: "opaque" }, { author: "a" }, { streamThreshold: 1 });
    expect(mf.last().url).toBe(`${BASE}/projects/p/commit?branch=main`);
  });

  it("maps a stale-base streaming commit (409) to ConflictError", async () => {
    const mf = mockFetch({ status: 409, json: { error: "stale base" } });
    await expect(
      endpoint(mf).commitStream("p", "main", "v4", [{ t: 0 }], { author: "a" }),
    ).rejects.toBeInstanceOf(ConflictError);
    expect(mf.last().url).toBe(`${BASE}/projects/p/commit-stream?branch=main`);
  });

  it("URL-encodes the project id in the path", async () => {
    const mf = mockFetch({ json: { version: "v1", branch: "b", sequence: 0 } });
    await endpoint(mf).commit("team/app", "b", "v0", {}, {});
    expect(mf.last().url).toBe(`${BASE}/projects/team%2Fapp/commit?branch=b`);
  });

  it("reads the branch head", async () => {
    const mf = mockFetch({ json: { version: "v9" } });
    expect(await endpoint(mf).headOf("p", "feature")).toBe("v9");
    expect(mf.last().url).toBe(`${BASE}/projects/p/head?branch=feature`);
  });

  it("shares a new project from an initial state and returns the first version", async () => {
    const initial = { elements: [{ id: "book" }] };
    const log = { author: "browser", timestamp: null, message: "init" };
    const mf = mockFetch({ json: { version: "v1", branch: "trunk", sequence: 0 } });
    const receipt = await endpoint(mf).share("p", initial, log);
    expect(mf.last().method).toBe("POST");
    // No client-chosen branch: a new project starts on the server default, reported back in the receipt's `branch`.
    expect(mf.last().url).toBe(`${BASE}/projects/p/share`);
    expect(mf.last().body).toEqual({ initial, log });
    expect(receipt).toEqual({ version: "v1", branch: "trunk", sequence: 0 });
  });

  it("share carries the optional metamodel + contentType when given", async () => {
    const mf = mockFetch({ json: { version: "v1", branch: "trunk", sequence: 0 } });
    await endpoint(mf).share("p", { elements: [] }, { author: "a", timestamp: null, message: "m" }, {
      metamodel: "rubric:book",
      contentType: "application/vnd.book+json",
    });
    expect(mf.last().body).toMatchObject({ metamodel: "rubric:book", contentType: "application/vnd.book+json" });
  });

  it("share publishes the containment policy when the app declares one", async () => {
    const mf = mockFetch({ json: { version: "v1", branch: "trunk", sequence: 0 } });
    await endpoint(mf).share("p", { elements: [] }, { author: "a", timestamp: null, message: "m" }, {
      containment: "owns,parts",
    });
    // The key the server reads (RepositoryHttpServer: body.get("containment")), in the same comma-separated
    // syntax the vellum.soft-conflicts.containment-features config key uses, so a published policy and a
    // declared one stay interchangeable.
    expect(mf.last().body).toMatchObject({ containment: "owns,parts" });
  });

  it("share omits containment entirely when the app declares none, rather than sending null", async () => {
    const mf = mockFetch({ json: { version: "v1", branch: "trunk", sequence: 0 } });
    await endpoint(mf).share("p", { elements: [] }, { author: "a", timestamp: null, message: "m" });
    // Absent, not null: the server distinguishes "published nothing" from "published an empty policy", and
    // falls back to its configured set only for the first. A null on the wire would publish emptiness, and
    // the two containment checks would then walk no edges and call every project clean.
    expect(mf.last().body).not.toHaveProperty("containment");
  });

  it("materializes a checkout (project state + version at head)", async () => {
    const project = { elements: [{ id: "book", attributes: { title: { k: "s", v: "orig" } } }] };
    const mf = mockFetch({ json: { project, version: "v9", branch: "trunk" } });
    expect(await endpoint(mf).checkout("p", "trunk")).toEqual({ project, version: "v9", branch: "trunk" });
    expect(mf.last().method).toBe("GET");
    expect(mf.last().url).toBe(`${BASE}/projects/p/checkout?branch=trunk`);
  });

  it("materializes a checkout at a specific past version", async () => {
    const project = { elements: [{ id: "book" }] };
    const mf = mockFetch({ json: { project, version: "v4", branch: "main" } });
    expect(await endpoint(mf).checkoutVersion("p", "v4")).toEqual({ project, version: "v4", branch: "main" });
    expect(mf.last().url).toBe(`${BASE}/projects/p/checkoutVersion?version=v4`);
  });

  it("reassembles a streamed checkout from its header and element lines", async () => {
    // The reading half of §3.2. `{elements: [...]}` is not a convention this client invented — it is exactly what the
    // server's `WireCodec.encodeProject` emits on the buffered route, built by encoding the same `elementIds()` in
    // the same order the stream writes them. So the value assembled here is the buffered response, not a paraphrase.
    const mf = streamingFetch([
      '{"version":"v9","branch":"trunk"}\n{"id":"a"}\n',
      '{"id":"b"}\n{"id":"c"}\n',
    ]);
    const result = await endpointOver(mf).checkoutStream("p", "trunk");
    expect(result).toEqual({ project: { elements: [{ id: "a" }, { id: "b" }, { id: "c" }] }, version: "v9", branch: "trunk" });
    expect(mf.last().method).toBe("GET");
    expect(mf.last().url).toBe(`${BASE}/projects/p/checkout-stream?branch=trunk`);
  });

  it("streams a checkout at a past version off its own route, with a null branch", async () => {
    // `branch: null` is what the server actually sends here, on the buffered route too: a version can sit on more
    // than one branch, so addressing one does not name a branch. The streaming reader required a string at first and
    // rejected every real by-version stream — the failure is the reason `CheckoutResult.branch` is now nullable.
    const mf = streamingFetch(['{"version":"v4","branch":null}\n{"id":"book"}\n']);
    const result = await endpointOver(mf).checkoutVersionStream("p", "v4");
    expect(result).toEqual({ project: { elements: [{ id: "book" }] }, version: "v4", branch: null });
    expect(mf.last().url).toBe(`${BASE}/projects/p/checkoutVersion-stream?version=v4`);
  });

  it("treats a header-only stream as an empty project, not as a failure", async () => {
    // A project with no elements is a legitimate state (everything in it was deleted), and its stream is one line.
    const mf = streamingFetch(['{"version":"v2","branch":"trunk"}\n']);
    expect(await endpointOver(mf).checkoutStream("p", "trunk")).toEqual({
      project: { elements: [] }, version: "v2", branch: "trunk",
    });
  });

  it("refuses a stream with no header rather than inventing a version", async () => {
    // An empty body would otherwise produce a checkout anchored at `undefined`, which a workspace would happily open
    // and then commit against — the failure would surface as a stale base much later, far from its cause.
    await expect(endpointOver(streamingFetch([])).checkoutStream("p", "trunk"))
      .rejects.toThrow(/did not begin with a \{version, branch\} header line/);
    await expect(endpointOver(streamingFetch(['{"branch":"trunk"}\n{"id":"a"}\n'])).checkoutStream("p", "trunk"))
      .rejects.toThrow(/did not begin with a \{version, branch\} header line/);
    // But a *missing* branch is fine — only `version` is required, because the by-version route sends null for it.
    expect(await endpointOver(streamingFetch(['{"version":"v1"}\n'])).checkoutStream("p", "trunk"))
      .toEqual({ project: { elements: [] }, version: "v1", branch: null });
  });

  it("surfaces a refused stream as the typed error, not as an empty checkout", async () => {
    // The server resolves a checkout fully before writing a byte precisely so this is possible: a caller must be able
    // to tell "you may not read this project" from "this project is empty".
    await expect(endpointOver(streamingFetch(['{"error":"forbidden"}'], { status: 403 })).checkoutStream("p", "trunk"))
      .rejects.toBeInstanceOf(ForbiddenError);
  });

  it("fetches the opaque operations between two versions (empty when absent)", async () => {
    const ops = [{ op: "add" }, { op: "set" }];
    const mf = mockFetch({ json: { operations: ops } });
    expect(await endpoint(mf).getChanges("p", "v1", "v3")).toEqual(ops);
    expect(mf.last().url).toBe(`${BASE}/projects/p/changes?from=v1&to=v3`);

    const empty = mockFetch({ json: {} });
    expect(await endpoint(empty).getChanges("p", "v1", "v3")).toEqual([]);
  });

  it("acquires and releases the sync lock, round-tripping the opaque token", async () => {
    const acquire = mockFetch({ json: { token: { id: "lock-1", owner: "alice" } } });
    const token = await endpoint(acquire).acquireLock("p");
    expect(acquire.last().method).toBe("POST");
    expect(acquire.last().url).toBe(`${BASE}/projects/p/lock`);
    expect(acquire.last().body).toEqual({});
    expect(token).toEqual({ id: "lock-1", owner: "alice" });

    const release = mockFetch({ text: "" });
    await endpoint(release).releaseLock("p", token);
    expect(release.last().url).toBe(`${BASE}/projects/p/unlock`);
    expect(release.last().body).toEqual({ token: { id: "lock-1", owner: "alice" } });
  });

  /**
   * Renewal completes the lock trio on this client, and its three answers are three different things.
   *
   * A refreshed token means the tenure continues. `null` means this server cannot renew, so the lease runs as it
   * was granted — the behaviour before renewal existed, and explicitly *not* a loss. A 423 means the lease is
   * already gone, which is the one case a caller must react to: the project changed hands, so whatever was
   * computed under that lock has to be redone rather than resent.
   */
  it("renews a lock lease, and tells a refusal apart from a server that cannot renew", async () => {
    const renewed = mockFetch({ json: { renewed: true, token: { id: "lock-1", owner: "alice" } } });
    const token = await endpoint(renewed).renewLock("p", { id: "lock-1", owner: "alice" });
    expect(renewed.last().method).toBe("POST");
    expect(renewed.last().url).toBe(`${BASE}/projects/p/renewlock`);
    expect(renewed.last().body).toEqual({ token: { id: "lock-1", owner: "alice" } });
    expect(token).toEqual({ id: "lock-1", owner: "alice" });

    // A server that does not support renewal answers renewed=false. Not an error, and not a lost lease.
    const unsupported = mockFetch({ json: { renewed: false } });
    expect(await endpoint(unsupported).renewLock("p", { id: "lock-1" })).toBeNull();

    // A lease already lost is refused, exactly as an acquire against a held project is.
    const lost = mockFetch({ status: 423, json: { error: "lock held" } });
    await expect(endpoint(lost).renewLock("p", { id: "lock-1" })).rejects.toBeInstanceOf(LockUnavailableError);
  });

  it("maps a stale-base commit (409) to ConflictError", async () => {
    const mf = mockFetch({ status: 409, json: { error: "base is stale" } });
    await expect(endpoint(mf).commit("p", "main", "v4", {}, {})).rejects.toBeInstanceOf(ConflictError);
  });

  it("maps a held lock (423) to LockUnavailableError", async () => {
    const mf = mockFetch({ status: 423, json: { error: "lock held" } });
    await expect(endpoint(mf).acquireLock("p")).rejects.toBeInstanceOf(LockUnavailableError);
  });

  it("maps an invalid model (422) to ValidationError and an oversize body (413) to PayloadTooLargeError", async () => {
    const invalid = mockFetch({ status: 422, json: { error: "constraint failed" } });
    await expect(endpoint(invalid).commit("p", "main", "v4", {}, {})).rejects.toBeInstanceOf(ValidationError);
    const tooBig = mockFetch({ status: 413, json: { error: "too large" } });
    await expect(endpoint(tooBig).commit("p", "main", "v4", {}, {})).rejects.toBeInstanceOf(PayloadTooLargeError);
  });
  /**
   * `history` existed on the `SyncEndpoint` seam and on every fake in this suite, but never on the real endpoint —
   * so `mergeFrom` was unreachable from a browser against a live server while every unit test passed. Caught by the
   * the browser-storage tier branch scenario, which is the first thing to drive a branch verb over the production transport.
   */
  it("lifts a branch's history to the id/previous chain a fork-point computation needs", async () => {
    const mf = mockFetch({
      json: {
        versions: [
          { id: "v1", previous: null, author: "a", message: "root", operations: 0, tags: [] },
          { id: "v2", previous: "v1", author: "a", message: "next", operations: 3, tags: ["rel"] },
        ],
      },
    });
    const chain = await endpoint(mf).history("p", "feature");
    expect(mf.last().method).toBe("GET");
    expect(mf.last().url).toBe(`${BASE}/projects/p/history?branch=feature`);
    // A null `previous` is dropped rather than carried as null: VersionLink.previous is optional, and the root is the
    // one version that genuinely has none.
    expect(chain).toEqual([{ id: "v1" }, { id: "v2", previous: "v1" }]);
  });

  it("reads an empty history as an empty chain rather than throwing", async () => {
    const mf = mockFetch({ json: {} });
    await expect(endpoint(mf).history("p", "trunk")).resolves.toEqual([]);
  });
});
