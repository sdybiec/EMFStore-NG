/**
 * The reserved-structure `File` node, as the browser reads and writes it — the counterpart to core's `FileNodes`
 * and the operations `DirectoryFacade.createFile` records on the desktop.
 *
 * **The whole design rests on one decision made elsewhere:** a file attachment is an *ordinary structure element*,
 * not a special case. Its content lives in the content-addressed blob store and the element holds only a
 * `blobHash` attribute pointing at it. That is why an attachment versions, checks out and merges like any model —
 * and why a file conflict is an ordinary attribute conflict on `blobHash`, needing no merge machinery of its own
 * (the Java tour's scene 17).
 *
 * The constants and the wire shapes here are **interop, not convention**. A `File` this module writes is opened by
 * the desktop workbench and the CLI, and a `File` they wrote is read here; the tags (`s` for a string, `l` for the
 * 64-bit size) are `WireCodec`'s, and getting one wrong produces an element that decodes to the wrong type on the
 * other side rather than an error here.
 */

/** The element type of a file attachment (core's `FileNodes.TYPE`). */
export const FILE_TYPE = "File";
/** Attribute: the content-addressed blob hash — the only link to the bytes (`FileNodes.BLOB_HASH`). */
export const BLOB_HASH = "blobHash";
/** Attribute: the size in bytes (`FileNodes.SIZE`). Encoded with the `l` tag: it is a Java `long`. */
export const SIZE = "size";
/** Attribute: the best-effort content type (`FileNodes.CONTENT_TYPE`). */
export const CONTENT_TYPE = "contentType";
/** Attribute: the node's name within its folder (`Structure.NAME`). */
export const NAME = "name";
/** Single-valued reference: the containing folder (`Structure.CONTAINER`). */
export const CONTAINER = "container";

/** A tagged wire value. */
interface WireValue {
  k: string;
  v: unknown;
}

/** An element as the wire carries it. */
interface WireElement {
  id: string;
  type: string;
  attributes: Record<string, WireValue>;
  references: Record<string, string[]>;
  maps: Record<string, unknown>;
  featureMaps: Record<string, unknown>;
  multiAttributes: Record<string, unknown>;
}

/**
 * A file attachment as an app sees it — the browser's `Attachment`. The bytes are **not** here: `blobHash` is the
 * only link to them, and they are fetched on demand by `AttachmentService.open`.
 */
export interface Attachment {
  /** The `File` element's id. */
  id: string;
  name: string;
  /** The containing folder element's id, or null for a file with no container. */
  folderId: string | null;
  blobHash: string;
  size: number;
  contentType: string;
}

/** The project shape these read: the wire element list a `WorkspaceFacade.project()` returns. */
interface WireProject {
  elements?: WireElement[];
}

function stringAttr(element: WireElement, feature: string): string {
  const value = element.attributes?.[feature];
  return value && typeof value.v === "string" ? value.v : "";
}

function numberAttr(element: WireElement, feature: string): number {
  const value = element.attributes?.[feature];
  if (value && typeof value.v === "number") return value.v;
  // A long travels as its decimal string (the engine's WireCodec: a JSON number cannot hold every long).
  return value && typeof value.v === "string" && /^-?\d+$/.test(value.v) ? Number(value.v) : 0;
}

/** A long in Vellum's wire form: `l` with its decimal string, as the engine's WireCodec writes and reads it. */
function longValue(n: number): { k: "l"; v: string } {
  return { k: "l", v: String(n) };
}

/** True when this element is a `File` node. */
export function isFileElement(element: unknown): boolean {
  return !!element && (element as WireElement).type === FILE_TYPE;
}

/** Reads one `File` element as an {@link Attachment}. */
export function toAttachment(element: WireElement): Attachment {
  return {
    id: element.id,
    name: stringAttr(element, NAME),
    folderId: element.references?.[CONTAINER]?.[0] ?? null,
    blobHash: stringAttr(element, BLOB_HASH),
    size: numberAttr(element, SIZE),
    contentType: stringAttr(element, CONTENT_TYPE),
  };
}

/** Every attachment in a project state; pass `folderId` to list one folder's files. */
export function attachmentsIn(project: unknown, folderId?: string): Attachment[] {
  const elements = (project as WireProject | null)?.elements ?? [];
  return elements
    .filter(isFileElement)
    .map(toAttachment)
    .filter((a) => folderId === undefined || a.folderId === folderId);
}

/** One attachment by element id, or null. */
export function attachmentById(project: unknown, id: string): Attachment | null {
  const elements = (project as WireProject | null)?.elements ?? [];
  const found = elements.find((e) => e.id === id && isFileElement(e));
  return found ? toAttachment(found) : null;
}

/**
 * Every `blobHash` a `File` node in this state references — core's `FileNodes.reachableBlobHashes`, and the set
 * `AttachmentService.uploadPending` scans. It is also, on the server, exactly the set blob GC treats as reachable,
 * which is why the two must agree on what counts as a reference.
 */
export function referencedHashes(project: unknown): Set<string> {
  const out = new Set<string>();
  for (const attachment of attachmentsIn(project)) {
    if (attachment.blobHash) out.add(attachment.blobHash);
  }
  return out;
}

/** The wire element a new `File` node is created from. */
function fileElement(id: string, name: string, blobHash: string, size: number, contentType: string): WireElement {
  return {
    id,
    type: FILE_TYPE,
    attributes: {
      [NAME]: { k: "s", v: name },
      [BLOB_HASH]: { k: "s", v: blobHash },
      [SIZE]: longValue(size),
      [CONTENT_TYPE]: { k: "s", v: contentType },
    },
    references: {},
    maps: {},
    featureMaps: {},
    multiAttributes: {},
  };
}

/**
 * The operations that add a `File` node — a create, then the container reference, exactly as the desktop's
 * `DirectoryFacade.createFile` records them. Two operations rather than one because the container is a reference,
 * and references are their own operation family; recording them together in one `edit` keeps them one unit of work
 * in the pending log.
 */
export function createFileOps(
  id: string,
  folderId: string | null,
  name: string,
  blobHash: string,
  size: number,
  contentType: string,
): unknown[] {
  const ops: unknown[] = [{ op: "createDelete", isDelete: false, elements: [fileElement(id, name, blobHash, size, contentType)] }];
  if (folderId !== null) {
    ops.push({ op: "singleRef", element: id, feature: CONTAINER, bidirectional: false, opposite: null, oldValue: null, newValue: folderId });
  }
  return ops;
}

/**
 * The operations that repoint a `File` at new bytes: a `blobHash` change, plus a `size` change when the size moved.
 * Both carry a faithful `oldValue`, because the server validates a change package against the state it applies to.
 */
export function replaceFileOps(current: Attachment, newHash: string, newSize: number): unknown[] {
  const ops: unknown[] = [
    { op: "attribute", element: current.id, feature: BLOB_HASH, oldValue: { k: "s", v: current.blobHash }, newValue: { k: "s", v: newHash } },
  ];
  if (current.size !== newSize) {
    ops.push({ op: "attribute", element: current.id, feature: SIZE, oldValue: longValue(current.size), newValue: longValue(newSize) });
  }
  return ops;
}

/**
 * The operation that moves a `File` node into another folder — **one** operation, on the file itself.
 *
 * `DirectoryFacade.doMove` records exactly this on the desktop, and the shape is worth a note because it is the
 * one containment model in this codebase that never needed a `reparent` operation. EMF and Rubric both store the
 * containment edge on the *parent*, as a list of children, so a move writes two different owner elements and the
 * pairwise conflict detector has no shared key to pair on — two authors moving one node produce operations that
 * look unrelated, and the child ends up in both parents. `container` stores the edge the other way round, on the
 * child, pointing up. So two authors moving one file write the same element and the same feature, the detector
 * pairs them on the rule it has always had, and a single-valued reference makes two containers unrepresentable
 * rather than merely invalid.
 *
 * `null` moves the file to the root. The `oldValue` is faithful because the server validates a change package
 * against the state it applies to, and because a reverse that restored the wrong folder is a broken undo.
 */
export function moveFileOps(current: Attachment, newFolderId: string | null): unknown[] {
  if (current.folderId === newFolderId) return [];
  return [
    {
      op: "singleRef",
      element: current.id,
      feature: CONTAINER,
      bidirectional: false,
      opposite: null,
      oldValue: current.folderId,
      newValue: newFolderId,
    },
  ];
}

/**
 * The operation that removes a `File` node. The **content is not deleted** — it lingers in the blob store until the
 * server's GC finds it unreferenced by every retained version, because an older version may still point at it.
 */
export function removeFileOps(current: Attachment): unknown[] {
  return [
    {
      op: "createDelete",
      isDelete: true,
      elements: [fileElement(current.id, current.name, current.blobHash, current.size, current.contentType)],
    },
  ];
}
