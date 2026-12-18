# Vellum Workbench — Drill-down: File / Blob Attachments (M9)

- **Status:** **Spec draft, implemented since.** M9 shipped: the kit's `BlobService` (attach/open/replace/remove
  with a local cache and commit-time upload) under
  `ui/handlers/{Attach,OpenAttachment,ReplaceAttachment,RemoveAttachment}Handler`, plus the choose-side
  file-conflict rendering in the Merge Wizard. Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§7.8, M9)
- **Grounded in:** `blob/{BlobStore,InMemoryBlobStore,FilesystemBlobStore}`, `api/BlobRef`,
  `client/…/RepositoryHttpClient.{putBlob,getBlob}`, the reserved structure (`Structure`, `NodeKind`,
  `StructuredEmfRepository`, `ResourcePerModelMapper`).

Attach arbitrary files (images, docs, non-model content) to a project so they **version with it**, appear in the
navigator, and download on demand — with **no binary 3-way merge** (choose-side only).

---

## 1. The key idea

The blob **content** lives in the existing content-addressed `BlobStore`; the project holds only a **reference**
(a SHA-256 hash) on a new **`File` node** in the reserved structure. Because that reference is a plain **attribute**,
**every existing mechanism works unchanged** — commit/update version it, history logs it, checkout brings it, and a
conflict on it is an ordinary attribute conflict the Merge Wizard resolves as *choose-side*. Only the bytes take the
blob path.

```mermaid
flowchart LR
  F["local file"] -->|putBlob bytes| BS["BlobStore<br/>(content-addressed, dedup, GC)"]
  BS -->|BlobRef hash| FN["File node<br/>{name, blobHash, size, type}"]
  FN --> STR["reserved structure resource"]
  STR -->|versions with the project| PRJ["versioned Project"]
  FN -. "download on demand (getBlob hash)" .-> BS
```

## 2. Required extension — a `File` node in the reserved structure

Today the structure metamodel has `ProjectStructure` / `Folder` / `Model` and `NodeKind {FOLDER, MODEL}`. Add a
`File` element and `NodeKind.FILE` (additive, like the ACL/topology extensions):

```text
// reserved 'structure' metamodel (StructuredEmfRepository) — NEW EClass
File:
    name        : String       // display name (e.g. "logo.png")
    blobHash    : String       // content-addressed BlobRef.hash  (the only link to content)
    size        : long
    contentType : String       // best-effort (by extension / probe)

NodeKind += FILE               // client DirNode(id, name, kind, path) gains FILE
```

A `File` lives under a `Folder`/`ProjectStructure` in the **structure resource**, so it is versioned by the same
`StructuredEmfRepository` path that versions models — no new persistence, no new endpoint for the *reference*.

## 3. Blob surfaces (all existing)

| Concern | Surface |
|---|---|
| store content | `BlobStore.put(byte[]/InputStream) → BlobRef(sha256)` — **dedup**: identical bytes stored once |
| read content | `BlobStore.get(ref) → byte[]` / `open(ref) → InputStream` |
| client upload | `RepositoryHttpClient.putBlob(bytes/stream) → BlobRef` (session-gated, streamed) |
| client download | `getBlob(ref) → bytes/stream` (`GET /blobs/{hash}`) |
| retention | `BlobStore.gc(reachable: Set<BlobRef>)` — §7 |

Content-addressing means the **hash is deterministic client-side**, which is what makes offline attach and dedup
work (§5).

## 4. Client `BlobService` (thin, over the above)

```text
class BlobService:                                  // repository-client
    cache: LocalBlobCache                           // hash → bytes, for offline attach + fast re-open

    attach(projectSpace, folderNode, localPath) -> FileNode:
        bytes = read(localPath)
        hash  = sha256(bytes)                        // same algorithm the store uses → dedup, offline-safe
        cache.put(hash, bytes)                        // available immediately, even offline
        node  = structure.addFile(folderNode, name(localPath), hash, size, contentType)  // a recorded change
        return node                                   // uploaded at commit time (§6)

    open(projectSpace, fileNode) -> bytes:
        return cache.get(fileNode.blobHash)
             ?? client.getBlob(new BlobRef(fileNode.blobHash))   // fetch + cache on first open

    replace(projectSpace, fileNode, localPath):
        bytes = read(localPath); hash = sha256(bytes); cache.put(hash, bytes)
        structure.setBlobHash(fileNode, hash)         // a set-attribute change (old hash may become unreferenced)

    remove(projectSpace, fileNode):
        structure.deleteFile(fileNode)                // a delete change; content stays until GC (§7)
```

**In memory, or in a folder.** The sketch above is the in-memory form: `LocalBlobCache`, a byte-budgeted LRU of
whole `byte[]` (64 MiB). A service built over a `LocalBlobFolder` keeps content on disk instead: attached content
is hashed while it is streamed into `pending/` and survives a restart until `uploadPending` streams it to
`putBlob(InputStream)` and moves it to `cache/`; fetched content is streamed into `cache/`, checked against its
hash, and evicted least recently opened first past the folder's budget (1 GiB by default). The streaming calls
(`attach`/`replace` with an `InputStream`, `openStream`) never hold a blob whole; the `byte[]` calls still work
and go through the folder. The workbench builds one service per open project space
(`BlobActions.serviceFor`), over `ProjectSpaceView.attachmentFolder()` — `attachments/` in the project's
workspace slot — when the workspace is on disk, and Attach, Replace, Open, Commit and Sync all use that one
service. (Before, Commit and Sync each built a fresh service with an empty cache, so content attached in the
workbench was never uploaded.)

## 5. Attach & open flows

```mermaid
sequenceDiagram
  actor U as User
  participant NAV as Model Explorer
  participant BSvc as BlobService
  participant PS as ProjectSpace
  U->>NAV: Attach file → pick "logo.png"
  NAV->>BSvc: attach(project, folder, path)
  BSvc->>BSvc: hash = sha256(bytes) — cache.put(hash)
  BSvc->>PS: add File node {name, hash, size, type}  (recorded change)
  BSvc-->>NAV: FILE node appears under the folder
  Note over PS: content uploaded at commit (putBlob) — the reference commits with the project
  U->>NAV: Open attached file
  NAV->>BSvc: open(fileNode)
  alt in local cache
    BSvc-->>NAV: bytes (immediate)
  else fetch
    BSvc->>PS: getBlob(hash) → bytes → cache
    BSvc-->>NAV: bytes → open externally / Save As
  end
```

## 6. Versioning, upload timing, checkout

- **Commit:** the File node (reference) is in the pending change package like any edit. Before pushing, upload any
  **cache-only** blobs referenced by pending File nodes (`putBlob`); then commit the structure change. Dedup means
  re-attaching an identical file uploads nothing.
- **Checkout / update:** brings the File **nodes** (references); **content is lazy** — `getBlob` on first *Open*,
  so checking out a project does not download every attachment.
- **History:** each version's structure carries the File node with the hash it had then; opening a historical
  version fetches that historical blob (immutable, content-addressed).

## 7. Blob retention (GC reachability — required wiring)

Content-addressed blobs are collected by `BlobStore.gc(reachable)`. **Reachability must include every File-node
`blobHash` across all retained versions**, or an attachment referenced only by history would be collected.

```text
reachableBlobs(project) = { File.blobHash for every File node in every retained version's structure }
// wire this set into the existing GC pass (VersioningEngine / retention), alongside snapshot reachability.
```

This is the one server-side change beyond the `File` node: teach GC that File nodes pin blobs.

## 8. Merge — choose-side, no binary merge

Because `blobHash` is an attribute, two clients replacing the **same** file produce an ordinary attribute conflict
on that node. The Merge Wizard (M6) renders it as **choose-side**:

- *Keep My file* → `ACCEPT_LOCAL` (my hash) · *Keep Their file* → `ACCEPT_INCOMING` (their hash).
- The renderer shows file name + size + short hash (and, for images, an optional thumbnail) rather than op text.
- No attempt to merge bytes — the two hashes are opaque.

Different files in the same folder (different nodes) do not conflict.

## 9. Navigator integration & progress

- **Actions:** *Attach File…*, *Open*, *Save As…*, *Replace…*, *Remove* on File nodes; *Attach File…* on folders.
- **Streaming:** large files use `putBlob(InputStream)` / streamed `getBlob` inside an Eclipse `Job` with progress
  + cancel; the UI never buffers a whole large file on the UI thread.
- **Decoration:** File nodes show size/type; a *not-yet-uploaded* badge until the next commit.

## 10. Edge cases

| Case | Handling |
|---|---|
| Re-attach identical bytes | same hash → dedup; no upload; may reuse an existing File node or add a second reference. |
| Offline attach | hashed + cached locally; File node created; upload deferred to commit. |
| Open a file whose blob is missing on the server | error with the hash; offer re-attach (bytes may still be in local cache). |
| Remove then GC | delete drops the reference; content lingers until it is unreferenced across **all** retained versions. |
| Very large file | streamed; optional size cap surfaced from server quota. |
| Rename | changes `File.name` only (a structure change); `blobHash` unchanged → no re-upload. |

## 11. Testing (M9)

- **Reuse:** `InMemoryBlobStoreTest` / `FilesystemBlobStoreTest` (content addressing + dedup already covered).
- **Round-trip (integration):** attach → commit → checkout on a second client → *Open* downloads identical bytes;
  re-attach identical file uploads nothing (dedup).
- **Lazy checkout:** checkout does not fetch blob content until *Open*.
- **Merge:** two clients replace the same file → choose-side resolves; different files → no conflict.
- **GC:** a blob referenced only by an older version survives GC; a fully-dereferenced blob is collected.
- **Offline:** attach offline → open from cache → commit uploads.

## 12. Steps feeding M9

1. **Structure extension** — `File` EClass + `NodeKind.FILE` (reserved metamodel) **+ round-trip test**. Pure SDK.
2. **GC reachability** — pin blobs from File nodes across versions (server) + test.
3. **`BlobService` + local cache** (client) over `putBlob`/`getBlob` + File-node CRUD; commit-time upload of
   cache-only blobs. Headless tests.
4. **Navigator actions + Jobs** — Attach/Open/Save As/Replace/Remove; streaming + progress.
5. **Merge rendering** — choose-side file rows in the Merge Wizard (M6 hook).
6. **Integration + SWTBot** — the round-trip, lazy, merge, and GC matrices.

Steps 1–3 are headless server/SDK (reuse the blob-store suites); 4–6 are RCP + the M6 merge hook.


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| `ProjectStructure` | **still `ProjectStructure`** — it is an EClass in `structure.ecore`, not a Java type. The client-side Java view of the same tree is `client.workspace.directory.{Structure,DirNode}`; `Structure` is a constants holder (`STRUCTURE_ROOT` + the feature names), not a rename of this EClass. |
| `File` / `Folder` / `Model` node kinds | `NodeKind.{FILE,FOLDER,MODEL}` on the client-side `DirNode`. The EClasses of those names still exist in `structure.ecore`; the enum is the client's projection of them, not a rename. |

Verified unchanged: `NodeKind.FILE` itself, `api.BlobRef`, the `blob` store family, and
`MergeChoice.{ACCEPT_LOCAL,ACCEPT_INCOMING}` for the choose-side path. Shipped as the kit's `BlobService` plus
`ui/handlers/{Attach,OpenAttachment,ReplaceAttachment,RemoveAttachment}Handler`.
