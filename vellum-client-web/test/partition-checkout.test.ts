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
 * The browser client's half of `docs/design/partition-scoped-reads.md`.
 *
 * Step 3's route, from this client. The route-parity guard recorded this as a debt whose blocker was step 4 —
 * which turned out to be wrong in substance: step 4 is the *EMF* proxy layer and this client has no EMF. What
 * it can do is read one partition, and fetch the next one by id; what it cannot do is resolve a reference
 * automatically, and these tests pin both halves so neither is mistaken for the other.
 */
describe("partition-scoped checkout", () => {
  it("asks for one partition at a branch head and reports what it did not receive", async () => {
    const mf = mockFetch((call: Captured): Reply => {
      const path = call.url.slice(BASE.length).split("?")[0];
      if (path === "/projects/lib/checkout-partition") {
        return {
          json: {
            scoped: true,
            root: "release-3",
            declaration: "c=contains,releases;f=releases",
            snapshotElementCount: 91,
            project: { elements: ["release-3", "r3-t0"] },
            version: "v1",
            branch: "trunk",
          },
        };
      }
      throw new Error(`unexpected ${path}`);
    });
    const client = endpoint(mf);

    const result = await client.checkoutPartition("lib", { branch: "trunk" }, "r3-t0");

    expect(result.scoped).toBe(true);
    if (!result.scoped) throw new Error("unreachable");
    expect(result.root).toBe("release-3");
    expect(result.snapshotElementCount).toBe(91);
    expect(result.version).toBe("v1");
    expect(mf.last().url).toContain("member=r3-t0");
    expect(mf.last().url).toContain("branch=trunk");
  });

  it("addresses a version when asked, which is what a caller resolving references must do", async () => {
    const mf = mockFetch((): Reply => ({
      json: {
        scoped: true,
        root: "release-4",
        declaration: "c=contains,releases;f=releases",
        snapshotElementCount: 91,
        project: {},
        version: "v1",
        branch: null,
      },
    }));
    const client = endpoint(mf);

    const result = await client.checkoutPartition("lib", { version: "v1" }, "release-4");

    expect(mf.last().url).toContain("version=v1");
    expect(mf.last().url).not.toContain("branch=");
    expect(result.scoped && result.branch).toBe(null);
  });

  it("treats the negative as an answer rather than an error", async () => {
    const mf = mockFetch((): Reply => ({ json: { scoped: false } }));
    const client = endpoint(mf);

    const result = await client.checkoutPartition("lib", { branch: "trunk" }, "release-3");

    // No throw: `scoped: false` means "read the whole project instead", not "the request failed". A client that
    // treated it as an error could not tell it from a mistyped project id, which is why the server answers 200.
    expect(result.scoped).toBe(false);
  });

  it("fetches the partition holding an id the fragment did not contain, at the same version", async () => {
    // The browser's substitute for step 4's automatic resolution: the fetch IS the resolution, driven by the
    // caller rather than by a proxy. Pinned so the difference from the Java client is visible in a test and not
    // only in prose.
    const asked: string[] = [];
    const mf = mockFetch((call: Captured): Reply => {
      const url = new URL(call.url);
      asked.push(`${url.searchParams.get("member")}@${url.searchParams.get("version")}`);
      return {
        json: {
          scoped: true,
          root: url.searchParams.get("member") === "release-4" ? "release-4" : "release-3",
          declaration: "c=contains,releases;f=releases",
          snapshotElementCount: 91,
          project: {},
          version: "v1",
          branch: null,
        },
      };
    });
    const client = endpoint(mf);

    const first = await client.checkoutPartition("lib", { version: "v1" }, "release-3");
    expect(first.scoped && first.root).toBe("release-3");

    // "release-4" was referenced by the fragment and not in it. The caller fetches it by id, at the version the
    // first fragment was read at -- branch would risk a head that has moved, mixing two versions.
    const second = await client.checkoutPartition("lib", { version: "v1" }, "release-4");
    expect(second.scoped && second.root).toBe("release-4");

    expect(asked).toEqual(["release-3@v1", "release-4@v1"]);
  });
});
