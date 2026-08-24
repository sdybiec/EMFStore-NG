import { describe, expect, it } from "vitest";
import { VellumTransport } from "../src/transport.js";
import {
  AuthError,
  ConflictError,
  ForbiddenError,
  NetworkError,
  NotFoundError,
  QuotaError,
  UnavailableError,
  VellumError,
} from "../src/errors.js";
import { fixedCorrelation, mockFetch } from "./support.js";

const BASE = "https://vellum.example";

function transport(mf: ReturnType<typeof mockFetch>): VellumTransport {
  return new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation });
}

describe("VellumTransport", () => {
  it("builds URLs, dropping undefined query values and trimming a trailing slash on the base", () => {
    const t = new VellumTransport({ baseUrl: `${BASE}/`, fetch: mockFetch({ json: {} }).fetch });
    expect(t.url("/projects")).toBe(`${BASE}/projects`);
    expect(t.url("/projects/a/head", { branch: "main", missing: undefined })).toBe(
      `${BASE}/projects/a/head?branch=main`,
    );
  });

  it("sends the correlation header on every request and the session header once set", async () => {
    const mf = mockFetch({ json: { ok: true } });
    const t = transport(mf);
    await t.request("GET", "/projects");
    expect(mf.last().headers["X-Correlation-Id"]).toBe("test-correlation");
    expect(mf.last().headers["X-Session-Id"]).toBeUndefined();

    t.setSession("sess-123");
    await t.request("GET", "/projects");
    expect(mf.last().headers["X-Session-Id"]).toBe("sess-123");
  });

  it("JSON-encodes a body and sets Content-Type; forwards an idempotency key", async () => {
    const mf = mockFetch({ json: {} });
    const t = transport(mf);
    await t.request("POST", "/x", { body: { a: 1 }, idempotencyKey: "key-9" });
    expect(mf.last().headers["Content-Type"]).toBe("application/json");
    expect(mf.last().headers["X-Idempotency-Key"]).toBe("key-9");
    expect(mf.last().body).toEqual({ a: 1 });
  });

  it("returns the parsed JSON on success and undefined for an empty body", async () => {
    const mfBody = mockFetch({ json: { value: 42 } });
    expect(await transport(mfBody).request("GET", "/x")).toEqual({ value: 42 });

    const mfEmpty = mockFetch({ text: "" });
    expect(await transport(mfEmpty).request("POST", "/logout")).toBeUndefined();
  });

  it.each([
    [401, AuthError],
    [403, ForbiddenError],
    [404, NotFoundError],
    [409, ConflictError],
    [500, VellumError],
  ])("maps status %i to the typed error", async (status, ctor) => {
    const mf = mockFetch({ status, json: { error: "boom" } });
    await expect(transport(mf).request("GET", "/x")).rejects.toBeInstanceOf(ctor);
    await expect(transport(mf).request("GET", "/x")).rejects.toMatchObject({ status, message: "boom" });
  });

  it("carries the quota scope on a 402", async () => {
    const mf = mockFetch({ status: 402, json: { error: "over budget" }, headers: { "X-Quota-Scope": "tenant" } });
    await expect(transport(mf).request("GET", "/x")).rejects.toMatchObject({
      status: 402,
      scope: "tenant",
    });
    await expect(transport(mf).request("GET", "/x")).rejects.toBeInstanceOf(QuotaError);
  });

  it("carries Retry-After on a 429/503 and exposes the correlation id the server echoed", async () => {
    const mf = mockFetch({
      status: 503,
      json: { error: "draining" },
      headers: { "Retry-After": "12", "X-Correlation-Id": "srv-abc" },
    });
    const err: UnavailableError = await transport(mf)
      .request("GET", "/x")
      .then(() => { throw new Error("expected a rejection"); })
      .catch((e: unknown) => e as UnavailableError);
    expect(err).toBeInstanceOf(UnavailableError);
    expect(err.retryAfterSeconds).toBe(12);
    expect(err.correlationId).toBe("srv-abc");
  });

  it("wraps a fetch rejection as a NetworkError (status 0)", async () => {
    const fetchThatThrows = async () => {
      throw new TypeError("Failed to fetch");
    };
    const t = new VellumTransport({ baseUrl: BASE, fetch: fetchThatThrows });
    const err: NetworkError = await t
      .request("GET", "/x")
      .then(() => { throw new Error("expected a rejection"); })
      .catch((e: unknown) => e as NetworkError);
    expect(err).toBeInstanceOf(NetworkError);
    expect(err.status).toBe(0);
    expect(err.cause).toBeInstanceOf(TypeError);
  });
});
