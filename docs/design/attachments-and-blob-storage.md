# Attachments and blob storage

*For anyone attaching files through a Vellum client, and for anyone operating the store behind them.*

An attachment is **two things kept deliberately apart**: a versioned `File` node in the project, carrying a hash
and nothing else, and the bytes themselves, living in a separate content-addressed store.

Almost every property below — offline attach, deduplication, cheap merges, garbage collection, and the one real
race — falls out of that split. The Workbench's own attachment milestone has its own drill-down at
[vellum-rcp-file-attachments.md](vellum-rcp-file-attachments.md); this is the layer under it, which every tier
shares.

---

## 1. The split, and what it buys

A `File` node's fields are ordinary structure attributes, so an attachment **versions, checks out, and merges
like any other model element**. The only link to content is a hash.

That has consequences worth naming, because each one would need building separately otherwise:

| Because the model holds a hash | You get |
|---|---|
| Change packages carry a reference, not bytes | Commits stay lean regardless of attachment size |
| The store is content-addressed | Identical bytes deduplicate; re-attaching the same file uploads nothing |
| A hash is immutable | A cached blob can never go stale, so evicting one is always safe |
| Attachment metadata is model content | History, diff, branch and merge work on attachments with no special case |

## 2. Hash on the client, upload at commit

`attach` hashes the bytes **client-side**, with the exact algorithm the store uses, then records the `File` node
and puts the bytes in a local cache. The upload happens later, as part of committing.

That ordering is what makes attaching work offline at all, and it produces a window this design has to be honest
about: between the attach and the upload, **the only copy of the user's file is the local cache**.

> The cache is not an optimization. A pending `File` node whose bytes were only ever in memory is a dangling
> reference after a reload — which is a worse outcome than refusing the attach.

Hence the browser's default cache is IndexedDB rather than memory. Attachments are **the one kind of local state
that cannot be re-derived**: a lost pending operation can be re-recorded from the model, and a lost blob cannot be
recovered from anything.

The desktop cache is bounded and evicts least-recently-used entries once past its byte budget, which is safe
precisely because of content addressing — an evicted blob is re-hashed or re-fetched on demand. One exception is
deliberate: a single blob larger than the whole budget is kept rather than evicted the instant it arrives.

## 3. The one real race, and the grace window

A commit references a blob; the blob was uploaded separately, moments earlier. The reachability set that drives
garbage collection is computed **from committed versions**, and therefore cannot see an upload in flight.

> A collection pass scheduled in that window deletes the blob, the commit then succeeds because nothing checks,
> and the repository holds a version whose `File` node names bytes that are gone.

The window is not microseconds. It is however long the client takes between the two calls: a large attachment on
a slow link, a user who attaches and keeps editing, an offline client that uploads on reconnect and commits after
a merge. Minutes — and an always-on server has no quiescent moment to schedule around.

The fix puts the knowledge where it already exists. **The store is the only party that knows when each blob
arrived**, so it holds a new blob for a grace period regardless of reachability. Twenty-four hours, and generous
on purpose:

> The cost of being too generous is disk that stays used a little longer. The cost of being too mean is a
> committed version pointing at bytes that no longer exist, which nothing can repair.

Git makes the same trade at two weeks.

One detail in that rule is easy to get backwards: **storing content that is already present refreshes its age.** A
second client uploading identical bytes deduplicates to the existing blob and is about to reference it, so the
clock that matters is the most recent upload, not the first.

## 4. Collection, and why history stays safe

A collection pass keeps every blob in a reachability set and collects the rest. The set is computed by unioning
the blob references of **all retained versions**, not just the heads.

That union is the whole safety argument: a blob referenced only by an older version is retained, so checking out
history never finds a dangling attachment. Retention policy decides which versions are retained; garbage
collection simply follows it.

The two-phase structure is worth copying for any reclaimer: **an injected reachability source, a store that
sweeps, and an age floor between them.** Each is independently testable, and the age floor is the only part that
knows about time.

## 5. Removing an attachment does not remove the bytes

`remove` drops the reference. `replace` repoints at new bytes, which may leave the old hash unreferenced. Neither
deletes anything from the store.

This is correct rather than lazy — the old version still references those bytes, and that version is still
checkable-out — but it has an operational consequence worth stating plainly: **attachment storage is reclaimed on
the retention and GC schedule, not when a user presses delete.** An operator asked "why is the blob store still
this size after we cleaned up?" is being asked about retention.

## 6. A file conflict is a narrow, recognisable shape

A file conflict is **exactly** this: both sides carry a `blobHash` attribute change on the *same* `File` node, at
different values. That is it.

Anything else — a non-file element, a one-sided change, a delete-versus-edit — is not matched and falls through
to ordinary conflict rendering. The narrowness is the point: a recogniser that tried to be helpful about
adjacent cases would start claiming file conflicts that are not, and the choose-side interface it drives only
makes sense when both sides genuinely name different content.

## 7. Streaming, on both ends

Uploads stream into the store with a size cap, and downloads stream back as a chunked response — neither buffers
the whole payload at the HTTP layer.

The filesystem store carries the same discipline further down: blobs live under a root sharded by a two-character
hash prefix, and the hash is computed **while streaming** the upload to a temporary file which is then atomically
moved into place. So a large blob is never materialised whole in memory, identical content deduplicates to one
file, and a torn upload leaves a temp file rather than a corrupt blob under a name that claims to be its hash.

Reads stream too, straight off the file.

## 8. What an adopter should know

1. **Attach works offline; the bytes are local until you commit.** If your platform's cache is not durable, an
   attach that survives a reload is a dangling reference.
2. **Deleting an attachment does not free space**, and should not — reclamation follows retention.
3. **Identical files cost nothing twice**, in the store or on the wire.
4. **Do not compute the hash differently anywhere.** The client, the store and the cache agree on one algorithm,
   and that agreement is what lets a file be openable before it has ever been uploaded.
5. **Do not schedule aggressive collection to reclaim space faster.** The grace window is the only thing standing
   between an in-flight attachment and an unrepairable version.
