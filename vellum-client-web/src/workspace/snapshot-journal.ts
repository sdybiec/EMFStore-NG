import type { WorkspaceStore } from "./store.js";

/**
 * The base snapshot of a browser workspace as a **checkpoint plus a journal** — the browser's form of the desktop's
 * `SnapshotJournal` (design ledger, 2026-12-10).
 *
 * <h2>Why</h2>
 * Every sync used to re-save the whole base project: encode it, then write it twice (staged, then in place). On a
 * 100,000-element model that was most of a browser update's six seconds, for an update that changed one attribute. A
 * sync changes the base by exactly the operations it applied — the incoming span for an update or a resolve, the
 * committed batch for a commit — so that is what is saved: one small entry per sync, beside a checkpoint that is not
 * rewritten.
 *
 * <h2>Layout</h2>
 * <ul>
 *   <li>The project's slot holds the <b>checkpoint</b>: the base project at one version, labelled with it
 *       ({@link checkpointBytes}). A slot written before the journal existed holds the bare project; its version is
 *       the one the pending log's header names, as it always was.</li>
 *   <li>Entries live at {@code <slot>#j1}, {@code #j2}, …, each {@code {from, to, ops}}: the operations that take the
 *       base from version {@code from} to {@code to}. They are numbered from the checkpoint, so they are found by
 *       reading on until one is missing; the store needs no listing.</li>
 * </ul>
 *
 * <h2>The commit point is unchanged</h2>
 * The pending log's {@code replace} still decides which state the workspace is in, because its header names the base
 * version. An entry is written <em>before</em> it, so a reboot that finds an entry beyond the version the header names
 * has found a sync that never committed, and drops it. Reopening replays entries from the checkpoint's version until
 * it reaches the header's; a chain that cannot reach it is refused rather than guessed at.
 *
 * <h2>Folding</h2>
 * The journal is folded into a new checkpoint when a reopen finds it long — more than {@link FOLD_AFTER_ENTRIES}
 * entries, or more than a quarter of the checkpoint's bytes — the desktop's thresholds. Folding writes the checkpoint
 * (one store write, which lands whole) and then deletes the entries; a crash between leaves a checkpoint at the header's
 * version and entries that start elsewhere, which the next reopen recognises as stale and deletes.
 */
export const FOLD_AFTER_ENTRIES = 256;

/** The operations that take a base from one version to the next. */
export interface JournalEntry {
  from: string;
  to: string;
  ops: unknown[];
}

/** A checkpoint as read: its version, or null for a slot written before the journal, and the project's JSON. */
export interface Checkpoint {
  version: string | null;
  projectJson: string;
}

/** The base a reopen rebuilds: the checkpoint, the entries to replay onto it, and what the journal holds besides. */
export interface JournalReplay {
  checkpoint: Checkpoint;
  /** The entries that lead from the checkpoint to the version the log names, in order. */
  chain: JournalEntry[];
  /** How many entries the store holds, chain and stale alike — every one of them is the journal's to delete. */
  stored: number;
  /** The chain's bytes, for the fold rule. */
  chainBytes: number;
  checkpointBytes: number;
}

/** A journal that does not lead from its checkpoint to the version the pending log names. */
export class SnapshotJournalError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SnapshotJournalError";
  }
}

const PREFIX = '{"journalCheckpoint":';
const encoder = new TextEncoder();
const decoder = new TextDecoder();

/**
 * A checkpoint's bytes: the project's JSON embedded unchanged after its version, so writing one costs a concatenation
 * and not a second encoding of the model.
 */
export function checkpointBytes(version: string, projectJson: string): Uint8Array {
  return encoder.encode(`${PREFIX}${JSON.stringify(version)},"project":${projectJson}}`);
}

/** Reads a checkpoint in either form: labelled, or a bare project from before the journal. */
export function readCheckpoint(bytes: Uint8Array): Checkpoint {
  const text = decoder.decode(bytes);
  if (!text.startsWith(PREFIX)) {
    return { version: null, projectJson: text };
  }
  // The version is a JSON string written by JSON.stringify, so the first `,"project":` after it ends it.
  const marker = ',"project":';
  const at = text.indexOf(marker, PREFIX.length);
  if (at < 0 || !text.endsWith("}")) {
    throw new SnapshotJournalError("the checkpoint is not in the form this client writes");
  }
  return {
    version: JSON.parse(text.slice(PREFIX.length, at)) as string,
    projectJson: text.slice(at + marker.length, text.length - 1),
  };
}

/** The slot an entry lives at: numbered from 1, beside the checkpoint's slot. */
export function entrySlot(slot: string, n: number): string {
  return `${slot}#j${n}`;
}

/** Writes entry {@code n}. A store write lands whole, so a reader sees all of it or none. */
export async function writeEntry(store: WorkspaceStore, slot: string, n: number, entry: JournalEntry): Promise<number> {
  const bytes = encoder.encode(JSON.stringify(entry));
  await store.writeSnapshot(entrySlot(slot, n), bytes);
  return bytes.byteLength;
}

/** Deletes entries from {@code first} on, up to {@code through} if known, else until one is missing. */
export async function deleteEntries(store: WorkspaceStore, slot: string, first: number, through?: number): Promise<void> {
  for (let n = first; through === undefined || n <= through; n++) {
    if (through === undefined && (await store.readSnapshot(entrySlot(slot, n))) === null) return;
    await store.deleteProject(entrySlot(slot, n));
  }
}

/** The bytes the base snapshot occupies: the checkpoint and every entry beside it. */
export async function footprint(store: Pick<WorkspaceStore, "readSnapshot">, slot: string): Promise<number> {
  let total = (await store.readSnapshot(slot))?.byteLength ?? 0;
  for (let n = 1; ; n++) {
    const entry = await store.readSnapshot(entrySlot(slot, n));
    if (entry === null) return total;
    total += entry.byteLength;
  }
}

/**
 * Reads the checkpoint and the entries that lead from it to {@code target}, the version the pending log names.
 *
 * <p>The checkpoint's version is its label; a bare checkpoint from before the journal takes the first entry's
 * {@code from}, or the target when there is none, since nothing else could have written beside it. Entries are taken
 * in order while each starts where the last ended; reading stops at the target. Entries that start anywhere else are
 * stale — a fold the crash cut short, or a sync that never reached its commit point — and are left for the caller to
 * delete. A chain that stops short of the target is refused: the base it would build is not the one the pending edits
 * were recorded against.
 */
export async function replay(store: WorkspaceStore, slot: string, bytes: Uint8Array, target: string | null): Promise<JournalReplay> {
  const checkpoint = readCheckpoint(bytes);
  const entries: { entry: JournalEntry; size: number }[] = [];
  for (let n = 1; ; n++) {
    const raw = await store.readSnapshot(entrySlot(slot, n));
    if (raw === null) break;
    entries.push({ entry: JSON.parse(decoder.decode(raw)) as JournalEntry, size: raw.byteLength });
  }
  const start = checkpoint.version ?? entries[0]?.entry.from ?? target;
  const chain: JournalEntry[] = [];
  let chainBytes = 0;
  let at = start;
  for (const { entry, size } of entries) {
    if (at === target || entry.from !== at) break;
    chain.push(entry);
    chainBytes += size;
    at = entry.to;
  }
  if (target !== null && at !== target) {
    throw new SnapshotJournalError(
      `the base snapshot of ${slot} reaches version ${at} and its pending log names ${target}; ` +
        "its pending edits are intact, but the base they were recorded against cannot be rebuilt",
    );
  }
  return {
    checkpoint: { version: start, projectJson: checkpoint.projectJson },
    chain,
    stored: entries.length,
    chainBytes,
    checkpointBytes: bytes.byteLength,
  };
}

/** Whether a reopen should fold the journal into a new checkpoint: the desktop's thresholds. */
export function shouldFold(entries: number, entryBytes: number, checkpointSize: number): boolean {
  return entries > FOLD_AFTER_ENTRIES || entryBytes * 4 > checkpointSize;
}
