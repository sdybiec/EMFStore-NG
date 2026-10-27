import { describe, expect, it } from "vitest";
import { RepositoryEndpoint } from "../src/endpoint.js";
import { VellumTransport } from "../src/transport.js";
import { fixedCorrelation, mockFetch, type Captured, type Reply } from "./support.js";

const BASE = "https://vellum.example";

function endpoint(mf: ReturnType<typeof mockFetch>): RepositoryEndpoint {
  return new RepositoryEndpoint(
    new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation }),
  );
}

/**
 * The declaration route, from the browser.
 *
 * ## Why this client has it at all
 *
 * `checkoutPartition` answering `scoped: false` has five causes, and before this route existed a browser could
 * only count the fallbacks — the same blind spot the Java client's `scopedCheckoutFallbacks` has. `declared:
 * false` identifies the one cause a caller can act on, and it is the cause that was true of **every** running
 * server until the publish path was wired: nothing could publish the fragmenting half, so no snapshot anywhere
 * carried a partitioning.
 *
 * These are wire-shape tests, so they pin the two things a mock cannot lie about usefully: that the negative is
 * read off the `declared` flag rather than from a status code, and that a publish sends both halves in one
 * request body.
 */
describe("the partitioning declaration", () => {
  it("reads the negative off the flag, because a project without one is not an error", async () => {
    const mf = mockFetch((call: Captured): Reply => {
      expect(call.method).toBe("GET");
      expect(call.url).toBe(`${BASE}/projects/lib/declaration`);
      return { json: { declared: false } };
    });

    const result = await endpoint(mf).declaration("lib");

    expect(result.declared).toBe(false);
    // The discriminated union is the point: a caller that got this far cannot read `containment` by accident.
    if (!result.declared) {
      expect("containment" in result).toBe(false);
    }
  });

  it("reads both halves back when one is published", async () => {
    const mf = mockFetch(
      (): Reply => ({ json: { declared: true, containment: "releases,contains", fragmenting: "releases" } }),
    );

    const result = await endpoint(mf).declaration("lib");

    expect(result).toEqual({ declared: true, containment: "releases,contains", fragmenting: "releases" });
  });

  it("publishes both halves in one request, because half a declaration names no cut", async () => {
    const seen: Captured[] = [];
    const mf = mockFetch((call: Captured): Reply => {
      seen.push(call);
      return { json: { declared: true, containment: "releases,contains", fragmenting: "releases" } };
    });

    const result = await endpoint(mf).setDeclaration("lib", "releases,contains", "releases");

    expect(seen).toHaveLength(1);
    expect(seen[0]!.method).toBe("POST");
    expect(seen[0]!.url).toBe(`${BASE}/projects/lib/declaration`);
    expect(seen[0]!.body).toEqual({
      containment: "releases,contains",
      fragmenting: "releases",
    });
    expect(result.declared).toBe(true);
  });

  it("sends an explicit null to retract, rather than omitting the half", async () => {
    const seen: Captured[] = [];
    const mf = mockFetch((call: Captured): Reply => {
      seen.push(call);
      return { json: { declared: false } };
    });

    const result = await endpoint(mf).setDeclaration("lib", "releases,contains", null);

    // Omitting the key would read on the server as "no value supplied" rather than "clear this", and the two
    // differ: one leaves the stored half in place and the other is the retraction the caller asked for.
    expect(seen[0]!.body).toEqual({ containment: "releases,contains", fragmenting: null });
    expect(result.declared).toBe(false);
  });

  it("escapes a project id in the path, like every other project-scoped route", async () => {
    const mf = mockFetch((call: Captured): Reply => {
      expect(call.url).toBe(`${BASE}/projects/a%2Fb/declaration`);
      return { json: { declared: false } };
    });

    await endpoint(mf).declaration("a/b");
  });
});
