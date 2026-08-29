import { describe, expect, it } from "vitest";
import { MetamodelGateway } from "../src/metamodels.js";
import { VellumTransport } from "../src/transport.js";
import { ForbiddenError } from "../src/errors.js";
import { fixedCorrelation, mockFetch } from "./support.js";

const BASE = "https://vellum.example";

function gateway(mf: ReturnType<typeof mockFetch>): MetamodelGateway {
  return new MetamodelGateway(new VellumTransport({ baseUrl: BASE, fetch: mf.fetch, correlationId: fixedCorrelation }));
}

/**
 * Compares byte sequences without vitest's per-element matcher, which costs seconds on a half-megabyte fixture.
 * Scans in a plain loop and only calls `expect` when something is actually wrong — so a failure still names the
 * index rather than dumping both arrays.
 */
function expectSameBytes(actual: Uint8Array | null, expected: Uint8Array, what: string): void {
  expect(actual, `${what}: got null`).not.toBeNull();
  const bytes = actual as Uint8Array;
  expect(bytes.length, `${what}: length`).toBe(expected.length);
  for (let i = 0; i < expected.length; i++) {
    if (bytes[i] !== expected[i]) {
      expect.fail(`${what}: byte ${i} is ${String(bytes[i])}, expected ${String(expected[i])}`);
    }
  }
}

/** The bytes every round-trip test uses: NUL, the top of the range, and two ASCII characters to make it readable. */
const AWKWARD = new Uint8Array([0, 1, 2, 253, 254, 255, 65, 66]);
/** What the server actually returned for those bytes, copied from a live probe rather than computed here. */
const AWKWARD_B64 = "AAEC/f7/QUI=";

describe("MetamodelGateway — project-scoped content (Option B(i))", () => {
  it("reads the project's .ecore bytes off metamodelContent", async () => {
    const mf = mockFetch({ json: { content: AWKWARD_B64 } });
    expect(await gateway(mf).contentOf("p")).toEqual(AWKWARD);
    expect(mf.last().method).toBe("GET");
    expect(mf.last().url).toBe(`${BASE}/projects/p/metamodelContent`);
  });

  it("answers null for a project with no metamodel uploaded, rather than throwing", async () => {
    // A project shared without a schema is a legitimate state — a legacy project, or one whose model is implicit —
    // and the server says so with content: null on a 200. An app must be able to tell that from a failure.
    expect(await gateway(mockFetch({ json: { content: null } })).contentOf("p")).toBeNull();
  });

  it("uploads content as base64 in the body", async () => {
    const mf = mockFetch({ json: { uploaded: "p" } });
    await gateway(mf).upload("p", AWKWARD);
    expect(mf.last().method).toBe("POST");
    expect(mf.last().url).toBe(`${BASE}/projects/p/metamodelContent`);
    expect(mf.last().body).toEqual({ content: AWKWARD_B64 });
  });

  it("surfaces the ADMINISTER refusal as ForbiddenError", async () => {
    // Writing a project's schema is an ADMINISTER operation — a contributor does not get to change what the project
    // is governed by — and the server answers 403. A caller branching on the typed hierarchy must see that.
    const mf = mockFetch({ status: 403, json: { error: "access denied: ada may not ADMINISTER on p" } });
    await expect(gateway(mf).upload("p", AWKWARD)).rejects.toBeInstanceOf(ForbiddenError);
  });

  it("URL-encodes a project id containing a slash", async () => {
    const mf = mockFetch({ json: { content: null } });
    await gateway(mf).contentOf("team/app");
    expect(mf.last().url).toBe(`${BASE}/projects/team%2Fapp/metamodelContent`);
  });
});

describe("MetamodelGateway — the server-wide catalog (Option B(ii))", () => {
  it("lists the catalog's nsURIs", async () => {
    const mf = mockFetch({ json: { nsUris: ["http://example.org/lib", "http://example.org/other"] } });
    expect(await gateway(mf).catalog()).toEqual(["http://example.org/lib", "http://example.org/other"]);
    expect(mf.last().url).toBe(`${BASE}/metamodels`);
  });

  it("treats a catalog with no nsUris key as empty", async () => {
    expect(await gateway(mockFetch({ json: {} })).catalog()).toEqual([]);
  });

  it("reads one entry's content and hash in a single request", async () => {
    const mf = mockFetch({ json: { content: AWKWARD_B64, hash: "abc123" } });
    expect(await gateway(mf).catalogEntry("http://example.org/lib")).toEqual({ content: AWKWARD, hash: "abc123" });
    expect(mf.last().url).toBe(`${BASE}/metamodels?nsUri=http%3A%2F%2Fexample.org%2Flib`);
    expect(mf.calls.length, "content and hash arrive together, so one round trip is enough").toBe(1);
  });

  it("answers null for an nsURI the catalog does not hold", async () => {
    expect(await gateway(mockFetch({ json: { content: null, hash: null } })).catalogEntry("http://nope")).toBeNull();
  });

  it("publishes to the catalog and returns the content hash", async () => {
    const mf = mockFetch({ json: { hash: "78725bf8" } });
    expect(await gateway(mf).publish("http://example.org/lib", AWKWARD)).toBe("78725bf8");
    expect(mf.last().method).toBe("POST");
    expect(mf.last().url).toBe(`${BASE}/metamodels`);
    expect(mf.last().body).toEqual({ nsUri: "http://example.org/lib", content: AWKWARD_B64 });
  });
});

describe("the base64 encoding on the wire", () => {
  it("round-trips every byte value", async () => {
    // An .ecore is arbitrary bytes: it can be UTF-16, carry a BOM, or hold anything above 0x7f. The transport is
    // JSON, so the encoding is the only thing standing between those bytes and silent corruption.
    const all = new Uint8Array(256);
    for (let i = 0; i < 256; i++) all[i] = i;

    const sent = mockFetch({ json: { uploaded: "p" } });
    await gateway(sent).upload("p", all);
    const encoded = (sent.last().body as { content: string }).content;

    expectSameBytes(await gateway(mockFetch({ json: { content: encoded } })).contentOf("p"), all,
      "all 256 byte values");
  });

  it("encodes an empty metamodel as an empty string, not as absent", async () => {
    const mf = mockFetch({ json: { uploaded: "p" } });
    await gateway(mf).upload("p", new Uint8Array(0));
    expect(mf.last().body).toEqual({ content: "" });
    // And "" must read back as zero bytes rather than as null — an uploaded-but-empty schema is not "no schema".
    expect(await gateway(mockFetch({ json: { content: "" } })).contentOf("p")).toEqual(new Uint8Array(0));
  });

  it("encodes a metamodel far larger than the argument limit of a spread call", async () => {
    // The reason `toBase64` chunks. `String.fromCharCode(...bytes)` passes one argument per byte, so a real .ecore
    // blows the call stack — a failure that appears only above some tens of thousands of bytes and never in a test
    // written against a small fixture. 512 KiB is comfortably past every engine's limit.
    const big = new Uint8Array(512 * 1024);
    for (let i = 0; i < big.length; i++) big[i] = (i * 37) & 0xff;

    const sent = mockFetch({ json: { uploaded: "p" } });
    await gateway(sent).upload("p", big);
    const encoded = (sent.last().body as { content: string }).content;
    expect(encoded.length, "base64 is 4 characters per 3 bytes").toBe(Math.ceil(big.length / 3) * 4);

    expectSameBytes(await gateway(mockFetch({ json: { content: encoded } })).contentOf("p"), big, "a 512 KiB .ecore");
  });

  it("encodes at every remainder of the three-byte group, across a chunk boundary", async () => {
    // Base64 encodes three bytes to four characters and pads the remainder, so an encoder that ran `btoa` per chunk
    // would pad *in the middle* of the output wherever a chunk boundary fell mid-group — and 0x8000 is not a
    // multiple of 3, so it always would. `toBase64` avoids that not by choosing a lucky chunk size but by chunking
    // only the `String.fromCharCode` calls and handing the whole assembled string to a single `btoa`. That is the
    // property this test pins: lengths on both sides of a chunk boundary must encode with padding at the end and
    // nowhere else. Written first with the opposite belief — that the chunk size had to be a multiple of three —
    // which the passing test disproved.
    for (const length of [1, 2, 3, 4, 5, 0x8000 - 1, 0x8000, 0x8000 + 1]) {
      const bytes = new Uint8Array(length);
      for (let i = 0; i < length; i++) bytes[i] = (i * 7 + 1) & 0xff;

      const sent = mockFetch({ json: { uploaded: "p" } });
      await gateway(sent).upload("p", bytes);
      const encoded = (sent.last().body as { content: string }).content;

      expect(encoded.includes("="), `length ${length}: padding may only appear at the end`)
        .toBe(encoded.endsWith("="));
      expectSameBytes(await gateway(mockFetch({ json: { content: encoded } })).contentOf("p"), bytes,
        `length ${length}`);
    }
  });
});
