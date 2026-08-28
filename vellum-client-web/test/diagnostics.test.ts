import { describe, expect, it, vi } from "vitest";
import { DiagnosticsRecorder, recordingFetch, recordingRpc } from "../src/diag/recorder.js";
import type { WorkspaceRpc } from "../src/runtime/facade.js";
import { VellumClient } from "../src/client.js";
import { mockFetch } from "./support.js";

/**
 * The Sync Trace recorder and its two decorators. The properties that matter for a diagnostics tool are that it
 * (a) never changes what the app sees, (b) never grows without bound, and (c) records the correlation id that
 * actually went on the wire — a trace whose ids do not join to the server's log is worth very little.
 */

/** A clock that advances a fixed step per read, so durations are exact instead of "greater than zero". */
function steppingClock(step = 10): () => number {
  let t = 1_000;
  return () => (t += step);
}

describe("DiagnosticsRecorder", () => {
  it("times an operation and records its summarized outcome", async () => {
    const recorder = new DiagnosticsRecorder({ now: steppingClock(25) });

    const out = await recorder.around("commit", "proj", async () => ({ status: "COMMITTED" }), (r) => r.status);

    expect(out).toEqual({ status: "COMMITTED" }); // the result passes through untouched
    const [row] = recorder.entries();
    expect(row!.op).toBe("commit");
    expect(row!.projectId).toBe("proj");
    expect(row!.status).toBe("COMMITTED");
    expect(row!.error).toBe(false);
    expect(row!.durationMillis).toBe(25);
    expect(row!.seq).toBe(1);
  });

  it("records a failure and rethrows it — recording must not swallow", async () => {
    const recorder = new DiagnosticsRecorder({ now: steppingClock() });

    await expect(recorder.around("update", "proj", async () => { throw new Error("stale base"); })).rejects.toThrow(
      "stale base",
    );

    const [row] = recorder.entries();
    expect(row!.status).toBe("ERROR");
    expect(row!.error).toBe(true);
    expect(row!.detail).toBe("stale base");
  });

  it("is a ring buffer: it keeps the newest `capacity` rows and never grows", () => {
    const recorder = new DiagnosticsRecorder({ capacity: 3, now: steppingClock(0) });
    for (let i = 0; i < 10; i++) {
      recorder.record({ startMillis: 0, durationMillis: 1, op: `op${i}`, projectId: null, correlationId: null, status: "OK", error: false, detail: null });
    }
    expect(recorder.size()).toBe(3);
    expect(recorder.entries().map((e) => e.op)).toEqual(["op7", "op8", "op9"]);
    expect(recorder.entries().map((e) => e.seq)).toEqual([8, 9, 10]); // ids stay monotonic across eviction
  });

  it("rejects a capacity that could not hold a row", () => {
    expect(() => new DiagnosticsRecorder({ capacity: 0 })).toThrow(/capacity/);
  });

  it("notifies subscribers on record and on clear, and stops after unsubscribe", () => {
    const recorder = new DiagnosticsRecorder();
    const seen = vi.fn();
    const stop = recorder.subscribe(seen);

    recorder.record({ startMillis: 0, durationMillis: 1, op: "a", projectId: null, correlationId: null, status: "OK", error: false, detail: null });
    expect(seen).toHaveBeenCalledTimes(1);

    recorder.clear();
    expect(seen).toHaveBeenCalledTimes(2);
    expect(recorder.size()).toBe(0);

    stop();
    recorder.record({ startMillis: 0, durationMillis: 1, op: "b", projectId: null, correlationId: null, status: "OK", error: false, detail: null });
    expect(seen).toHaveBeenCalledTimes(2);
  });

  it("exports NDJSON — one parseable object per line", () => {
    const recorder = new DiagnosticsRecorder({ now: steppingClock(0) });
    recorder.record({ startMillis: 5, durationMillis: 2, op: "a", projectId: "p", correlationId: "c1", status: "OK", error: false, detail: null });
    recorder.record({ startMillis: 7, durationMillis: 3, op: "b", projectId: "p", correlationId: null, status: "ERROR", error: true, detail: "boom" });

    const lines = recorder.toNdjson().split("\n");
    expect(lines).toHaveLength(2);
    expect(JSON.parse(lines[0]!)).toMatchObject({ op: "a", correlationId: "c1" });
    expect(JSON.parse(lines[1]!)).toMatchObject({ op: "b", error: true, detail: "boom" });
  });

  it("summarizes count, errors and the slowest row", () => {
    const recorder = new DiagnosticsRecorder();
    recorder.record({ startMillis: 0, durationMillis: 5, op: "fast", projectId: null, correlationId: null, status: "OK", error: false, detail: null });
    recorder.record({ startMillis: 0, durationMillis: 90, op: "slow", projectId: null, correlationId: null, status: "OK", error: false, detail: null });
    recorder.record({ startMillis: 0, durationMillis: 1, op: "bad", projectId: null, correlationId: null, status: "ERROR", error: true, detail: null });

    expect(recorder.summary()).toMatchObject({ count: 3, errors: 1, totalMillis: 96 });
    expect(recorder.summary().slowest!.op).toBe("slow");
  });

  it("summarizes an empty recorder without a slowest row", () => {
    expect(new DiagnosticsRecorder().summary()).toEqual({ count: 0, errors: 0, totalMillis: 0, slowest: null });
  });
});

describe("recordingFetch", () => {
  it("records the real X-Correlation-Id the transport put on the wire", async () => {
    const recorder = new DiagnosticsRecorder();
    const inner = mockFetch({ json: { projects: [] } });
    const client = VellumClient.open("https://vellum.example", {
      fetch: recordingFetch(inner.fetch, recorder),
      correlationId: () => "corr-42",
    });

    await client.projects.listProjects();

    const [row] = recorder.entries();
    expect(row!.op).toBe("GET /projects"); // path only — the query string is dropped so calls group
    expect(row!.correlationId).toBe("corr-42");
    expect(row!.status).toBe("200");
    expect(row!.error).toBe(false);
  });

  it("marks a non-2xx as an error but still returns the response", async () => {
    const recorder = new DiagnosticsRecorder();
    const inner = mockFetch({ status: 503, json: {} });
    const wrapped = recordingFetch(inner.fetch, recorder);

    const response = await wrapped("https://vellum.example/readyz", { method: "GET", headers: {} });

    expect(response.status).toBe(503); // interpreting it is the transport's job, not the recorder's
    expect(recorder.entries()[0]).toMatchObject({ op: "GET /readyz", status: "503", error: true });
  });

  it("records a transport-level rejection and rethrows it", async () => {
    const recorder = new DiagnosticsRecorder();
    const offline = (async () => {
      throw new TypeError("Failed to fetch");
    }) as never;

    await expect(recordingFetch(offline, recorder)("https://vellum.example/projects", { method: "GET" })).rejects.toThrow(
      "Failed to fetch",
    );
    expect(recorder.entries()[0]).toMatchObject({ status: "ERROR", error: true, detail: "Failed to fetch" });
  });
});

describe("recordingRpc", () => {
  it("records each worker verb with the status it resolved to", async () => {
    const recorder = new DiagnosticsRecorder();
    const rpc: WorkspaceRpc = {
      call: async <T>(method: string) =>
        (method === "commit" ? { status: "COMMITTED", version: "v2" } : undefined) as T,
    };

    const wrapped = recordingRpc(rpc, recorder, "proj");
    await wrapped.call("record", [{ op: "a" }]);
    await wrapped.call("commit", "msg");

    expect(recorder.entries().map((e) => [e.op, e.status])).toEqual([
      ["ws.record", "OK"],
      ["ws.commit", "COMMITTED"],
    ]);
    expect(recorder.entries().every((e) => e.projectId === "proj")).toBe(true);
    expect(recorder.entries().every((e) => e.correlationId === null)).toBe(true); // no HTTP of its own
  });

  it("falls back to `phase` for the commit-with-rebase shape", async () => {
    const recorder = new DiagnosticsRecorder();
    const rpc: WorkspaceRpc = { call: async <T>() => ({ phase: "commit" }) as T };

    await recordingRpc(rpc, recorder).call("commitWithRebase", "msg");

    expect(recorder.entries()[0]!.status).toBe("commit");
  });
});
