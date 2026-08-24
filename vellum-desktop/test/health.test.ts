import { describe, expect, it, vi } from "vitest";
import { httpReadyProbe } from "../src/health.js";
import { ServerNotReadyError } from "../src/errors.js";

const noSleep = () => Promise.resolve();

describe("httpReadyProbe", () => {
  it("resolves as soon as the server answers, whatever the status", async () => {
    // A 404 still proves the port is up and routing.
    const fetchImpl = vi.fn(async () => new Response("nope", { status: 404 })) as unknown as typeof fetch;
    await expect(httpReadyProbe("http://127.0.0.1:9", { fetch: fetchImpl, sleep: noSleep })).resolves.toBeUndefined();
    expect(fetchImpl).toHaveBeenCalledTimes(1);
  });

  it("retries connection failures until the server comes up", async () => {
    let calls = 0;
    const fetchImpl = vi.fn(async () => {
      calls += 1;
      if (calls < 3) {
        throw new Error("ECONNREFUSED");
      }
      return new Response("", { status: 200 });
    }) as unknown as typeof fetch;

    await httpReadyProbe("http://127.0.0.1:9", { fetch: fetchImpl, sleep: noSleep }, { attempts: 5, delayMs: 1 });
    expect(calls).toBe(3);
  });

  it("throws ServerNotReadyError after exhausting the attempt budget", async () => {
    const fetchImpl = vi.fn(async () => {
      throw new Error("ECONNREFUSED");
    }) as unknown as typeof fetch;

    await expect(
      httpReadyProbe("http://127.0.0.1:9", { fetch: fetchImpl, sleep: noSleep }, { attempts: 4, delayMs: 1 }),
    ).rejects.toBeInstanceOf(ServerNotReadyError);
    expect(fetchImpl).toHaveBeenCalledTimes(4);
  });

  it("probes baseUrl + path, normalizing a trailing slash", async () => {
    const seen: string[] = [];
    const fetchImpl = vi.fn(async (url: string) => {
      seen.push(url);
      return new Response("", { status: 200 });
    }) as unknown as typeof fetch;

    await httpReadyProbe("http://127.0.0.1:8080/", { fetch: fetchImpl, sleep: noSleep }, { path: "/health" });
    expect(seen).toEqual(["http://127.0.0.1:8080/health"]);
  });
});
