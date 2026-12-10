// The browser host's durable base — a labelled checkpoint plus a journal of the operations each sync applied — as the
// Node runners mirror it. `vellum-client-web/src/workspace/snapshot-journal.ts` and `WorkspaceHost.flush` are the
// implementation; this is the copy the two runners that stand in for the host use (`run-parity-store.mjs`,
// `torture/engine-soak.mjs`), because the workflow that runs them builds no TypeScript. One copy for both, so they
// cannot drift from each other; the layout is pinned against the TypeScript by `snapshot-journal.test.ts`.
//
// What it guarantees is the host's: the pending log's replace is the only commit point. A sync that moved the base by
// known operations writes them as entry `<slot>#j<n>` before it; anything else stages the whole base, replaces the
// log, then writes a labelled checkpoint. A reopen replays entries from the checkpoint's version to the one the log
// names and deletes the rest. These runners never fold; folding is the host's and is tested there.

const enc = new TextEncoder();
const dec = new TextDecoder();
const CHECKPOINT = '{"journalCheckpoint":';
const PROJECT = ',"project":';

export function checkpointBytes(version, projectJson) {
  return enc.encode(`${CHECKPOINT}${JSON.stringify(version)}${PROJECT}${projectJson}}`);
}

export function readCheckpoint(bytes) {
  const text = dec.decode(bytes);
  if (!text.startsWith(CHECKPOINT)) return { version: null, projectJson: text };
  const at = text.indexOf(PROJECT, CHECKPOINT.length);
  return { version: JSON.parse(text.slice(CHECKPOINT.length, at)), projectJson: text.slice(at + PROJECT.length, text.length - 1) };
}

/**
 * The host's base persistence over `store` and `pendingLog` for one slot. `sessionOf()` returns the live session;
 * `header(version)` builds the log header the caller keeps (with its commit token).
 */
export function journalledBase({ bundle, store, pendingLog, slot, projectId, sessionOf, header }) {
  const staged = `${slot}#staged`;
  const entrySlot = (n) => `${slot}#j${n}`;
  let persistedVersion = null;
  let journalLength = 0;

  async function deleteEntries(first, through) {
    for (let n = first; through === undefined || n <= through; n++) {
      if (through === undefined && (await store.readSnapshot(entrySlot(n))) === null) return;
      await store.deleteProject(entrySlot(n));
    }
  }

  return {
    /** Writes a fresh workspace's base: a bare checkpoint, at the version the log is about to name. */
    async fresh(initialBase, initialVersion) {
      await deleteEntries(1);
      await store.writeSnapshot(slot, enc.encode(JSON.stringify(initialBase)));
      pendingLog.writeHeader(header(initialVersion));
      persistedVersion = initialVersion;
      journalLength = 0;
    },

    /** Persists the session's base at `baseVersion`, journalling `delta` when the base moved by exactly that. */
    async flush(baseVersion, delta) {
      const session = sessionOf();
      const records = JSON.parse(session.pending()).map((op) => enc.encode(JSON.stringify(op)));
      if (delta !== undefined && persistedVersion !== null && persistedVersion !== baseVersion && session.advanceBase) {
        const n = journalLength + 1;
        await store.writeSnapshot(entrySlot(n), enc.encode(JSON.stringify({ from: persistedVersion, to: baseVersion, ops: delta })));
        pendingLog.replace(records, header(baseVersion)); // the commit point
        journalLength = n;
        persistedVersion = baseVersion;
        return;
      }
      const baseProject = session.baseProject();
      await store.writeSnapshot(staged, enc.encode(JSON.stringify({ version: baseVersion, project: baseProject })));
      pendingLog.replace(records, header(baseVersion)); // the commit point
      await store.writeSnapshot(slot, checkpointBytes(baseVersion, baseProject));
      await deleteEntries(1, journalLength);
      await store.deleteProject(staged);
      journalLength = 0;
      persistedVersion = baseVersion;
    },

    /** The checkpoint bytes, a staged whole base promoted first if the log names its version; null if none. */
    async recovered() {
      const stagedBytes = await store.readSnapshot(staged);
      if (stagedBytes) {
        const { version, project } = JSON.parse(dec.decode(stagedBytes));
        if (pendingLog.readHeader()?.baseVersion === version) await store.writeSnapshot(slot, checkpointBytes(version, project));
        await store.deleteProject(staged);
      }
      return store.readSnapshot(slot);
    },

    /** A session on the base the log names: the checkpoint, then each entry to that version. Stale entries deleted. */
    async rebuilt(bytes, fallbackVersion) {
      const { version, projectJson } = readCheckpoint(bytes);
      const entries = [];
      for (let n = 1; ; n++) {
        const raw = await store.readSnapshot(entrySlot(n));
        if (raw === null) break;
        entries.push(JSON.parse(dec.decode(raw)));
      }
      const target = pendingLog.readHeader()?.baseVersion ?? null;
      let at = version ?? entries[0]?.from ?? target ?? fallbackVersion;
      const session = bundle.openSession(projectJson, projectId, at);
      let chain = 0;
      for (const e of entries) {
        if (at === target || e.from !== at) break;
        session.advanceBase(JSON.stringify(e.ops), e.to);
        at = e.to;
        chain++;
      }
      if (target !== null && at !== target) throw new Error(`the journal reaches ${at} and the log names ${target}`);
      if (entries.length > chain) await deleteEntries(chain + 1, entries.length);
      journalLength = chain;
      persistedVersion = session.baseVersion();
      return session;
    },

    /** How many entries the journal holds: what a runner reports, so a run that journalled nothing is visible. */
    journalLength: () => journalLength,
  };
}
