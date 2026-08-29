import type { WorkspaceStore } from "./store.js";
import { DEFAULT_BRANCH } from "../branches.js";

/**
 * The browser workspace **registry** (ADR 0015 phase 4) — the catalog of projects checked out locally, mirroring the
 * Java `WorkspaceSdk.list()`. It is the counterpart to the per-project {@link WorkspaceHost}: the host owns *one*
 * workspace's state (snapshot + pending log), while the registry is the cross-project index of *which* workspaces
 * exist, persisted through the {@link WorkspaceStore}'s registry blob (`loadRegistry` / `saveRegistry`) so it survives
 * reloads. An app registers a project after a successful `share` / `checkout`, lists the catalog to populate a
 * "your projects" view, and removes an entry when it forgets the workspace.
 *
 * <p>Entries are lightweight metadata only — never model content (that is the snapshot's job). The store persists the
 * catalog as an opaque JSON blob, so the registry never leaks a session token (spec §13.2).
 */

/** One catalog entry: a locally checked-out project and where it is anchored. */
export interface WorkspaceEntry {
  projectId: string;
  /** The branch the workspace tracks (defaults to {@link DEFAULT_BRANCH} when registering without one). */
  branch: string;
  /** The base version the workspace is anchored at (advanced on update/commit; refresh via {@link WorkspaceRegistry.register}). */
  baseVersion: string;
  /** Optional human label for the project (e.g. a display name). */
  name?: string;
}

/** The persisted catalog shape (versioned so the blob format can evolve). */
interface RegistryBlob {
  version: 1;
  entries: WorkspaceEntry[];
}

const encoder = new TextEncoder();
const decoder = new TextDecoder();

/** The subset of {@link WorkspaceStore} the registry needs — just the registry-blob accessors. */
export type RegistryStore = Pick<WorkspaceStore, "loadRegistry" | "saveRegistry">;

export class WorkspaceRegistry {
  constructor(private readonly store: RegistryStore) {}

  /** The catalog of locally checked-out projects, in registration order. */
  async list(): Promise<WorkspaceEntry[]> {
    return (await this.read()).entries;
  }

  /** The entry for `projectId`, or null if it is not checked out locally. */
  async get(projectId: string): Promise<WorkspaceEntry | null> {
    return (await this.list()).find((e) => e.projectId === projectId) ?? null;
  }

  /** Whether `projectId` is checked out locally. */
  async has(projectId: string): Promise<boolean> {
    return (await this.get(projectId)) !== null;
  }

  /**
   * Adds or updates an entry (keyed by `projectId`) — call after a successful `share` / `checkout`, and again to
   * refresh `baseVersion` after an update/commit. `branch` defaults to {@link DEFAULT_BRANCH}.
   */
  async register(entry: { projectId: string; branch?: string; baseVersion: string; name?: string }): Promise<void> {
    const blob = await this.read();
    const next: WorkspaceEntry = {
      projectId: entry.projectId,
      branch: entry.branch ?? DEFAULT_BRANCH,
      baseVersion: entry.baseVersion,
      ...(entry.name !== undefined ? { name: entry.name } : {}),
    };
    const others = blob.entries.filter((e) => e.projectId !== entry.projectId);
    await this.write({ version: 1, entries: [...others, next] });
  }

  /**
   * Removes `projectId` from the catalog. A missing id is a no-op. A registry-aware {@link WorkspaceFacade} (one given a
   * `WorkspaceContext`) calls this for you as part of an atomic `forget`; call it directly only when managing the
   * registry by hand.
   */
  async remove(projectId: string): Promise<void> {
    const blob = await this.read();
    const entries = blob.entries.filter((e) => e.projectId !== projectId);
    if (entries.length !== blob.entries.length) {
      await this.write({ version: 1, entries });
    }
  }

  private async read(): Promise<RegistryBlob> {
    const bytes = await this.store.loadRegistry();
    if (!bytes) {
      return { version: 1, entries: [] };
    }
    try {
      const parsed = JSON.parse(decoder.decode(bytes)) as Partial<RegistryBlob>;
      return { version: 1, entries: Array.isArray(parsed.entries) ? parsed.entries : [] };
    } catch {
      return { version: 1, entries: [] }; // a corrupt blob reads as empty rather than throwing
    }
  }

  private async write(blob: RegistryBlob): Promise<void> {
    await this.store.saveRegistry(encoder.encode(JSON.stringify(blob)));
  }
}
