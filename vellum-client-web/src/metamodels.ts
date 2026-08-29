import type { VellumTransport } from "./transport.js";

/**
 * The **metamodel** surface: an SPA's access to the schema it is editing against.
 *
 * <p>Two endpoints, deliberately different in scope, and the difference is the whole design (ADR 0008):
 *
 * <ul>
 *   <li><b>Option B(i) — project-scoped.</b> `GET`/`POST /projects/{id}/metamodelContent` is *this project's*
 *       `.ecore` bytes. Reading needs READ; writing needs ADMINISTER, because the schema a project is governed by is
 *       not something a contributor gets to change.</li>
 *   <li><b>Option B(ii) — server-wide.</b> `/metamodels` is a content-addressed catalog keyed by nsURI. A metamodel
 *       is a *shared* schema — many projects use one — so it is not project-scoped and needs only a session. This is
 *       what an app offering a choice of metamodel lists from.</li>
 * </ul>
 *
 * <p><b>Bytes, not base64.</b> The wire carries the content base64-encoded inside JSON, the same way `exportHistory`
 * does, because it rides the ordinary request/response path rather than a binary one. That encoding is a transport
 * detail and stops here: this gateway takes and returns `Uint8Array`, like {@link BlobTransport} does. A caller that
 * had to know about base64 would be a caller that could get it wrong, and an `.ecore` is arbitrary bytes — it can be
 * UTF-16 or carry a BOM, and neither survives being treated as a string.
 *
 * <p><b>Why this exists now.</b> `RepositoryGateway.metamodelOf` returns the project's metamodel *identifier* and has
 * since ADR 0008; the browser could name the schema it was editing and never fetch it, so it could not render or
 * validate against it, and an app offering a choice of metamodel had no way to list what the server held. Both were
 * recorded in `ClientRouteParityTest.KNOWN_GAPS` rather than silently tolerated.
 */
export class MetamodelGateway {
  constructor(private readonly transport: VellumTransport) {}

  /**
   * This project's metamodel content (Option B(i)) — the `.ecore` bytes, or `null` when none was uploaded. Requires
   * READ. A project shared without a metamodel (a legacy project, or one whose schema is implicit) answers `null`,
   * which is a state rather than a failure.
   */
  async contentOf(projectId: string): Promise<Uint8Array | null> {
    const reply = await this.transport.request<{ content: string | null }>(
      "GET", `/projects/${seg(projectId)}/metamodelContent`,
    );
    return reply.content === null || reply.content === undefined ? null : fromBase64(reply.content);
  }

  /**
   * Uploads this project's metamodel content (Option B(i)). **Requires ADMINISTER** — the server answers 403 to
   * anyone else, which surfaces as a `ForbiddenError`. The server stores the bytes opaquely and never parses them.
   */
  async upload(projectId: string, ecore: Uint8Array): Promise<void> {
    await this.transport.request<{ uploaded: string }>(
      "POST", `/projects/${seg(projectId)}/metamodelContent`, { body: { content: toBase64(ecore) } },
    );
  }

  /** Every nsURI the server-wide catalog holds (Option B(ii)) — what a metamodel picker is populated from. */
  async catalog(): Promise<string[]> {
    const reply = await this.transport.request<{ nsUris?: string[] }>("GET", "/metamodels");
    return reply.nsUris ?? [];
  }

  /**
   * One catalog entry (Option B(ii)): its content and the server's content hash, or `null` when the nsURI is not in
   * the catalog.
   *
   * <p>Content and hash come back together in one response, so this is one round trip where the desktop client's
   * `catalogMetamodel` + `catalogMetamodelHash` are two. That is not a divergence in the wire — it is the same `GET
   * /metamodels?nsUri=` both times — only in how much of one response each client chooses to read.
   *
   * <p>The hash is the lowercase-hex SHA-256 of the content, so a caller can verify it against `sha256Hex` rather
   * than trusting it. The conformance contract does exactly that.
   */
  async catalogEntry(nsUri: string): Promise<{ content: Uint8Array; hash: string } | null> {
    const reply = await this.transport.request<{ content: string | null; hash: string | null }>(
      "GET", "/metamodels", { query: { nsUri } },
    );
    if (reply.content === null || reply.content === undefined) {
      return null;
    }
    return { content: fromBase64(reply.content), hash: reply.hash ?? "" };
  }

  /**
   * Puts a metamodel into the server-wide catalog under `nsUri` (Option B(ii)) and returns its content hash. Needs
   * only a session: the catalog is shared, not owned by a project.
   */
  async publish(nsUri: string, ecore: Uint8Array): Promise<string> {
    const reply = await this.transport.request<{ hash: string }>(
      "POST", "/metamodels", { body: { nsUri, content: toBase64(ecore) } },
    );
    return reply.hash;
  }
}

/** One path segment, encoded — a project id may contain a slash. */
const seg = (value: string) => encodeURIComponent(value);

/**
 * Bytes to base64, in chunks.
 *
 * The chunking is not premature: `btoa(String.fromCharCode(...bytes))` spreads every byte as a separate argument, so
 * a metamodel of any real size overflows the call stack — a failure that appears only above some tens of thousands
 * of bytes and never in a test written against a small fixture. Same reason the contract's large-content check
 * exists.
 */
function toBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

/** Base64 to bytes. `atob` yields one character per byte, so the mapping is direct. */
function fromBase64(text: string): Uint8Array {
  const binary = atob(text);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}
