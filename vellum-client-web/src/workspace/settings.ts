import type { WorkspaceStore } from "./store.js";

/**
 * A persisted, namespaced string key/value store — the browser realization of the Java client kit's `KeyValueStore`
 * (ADR 0011 / ADR 0016 phase 3). It is where the SDK's small durable settings live (the {@link ConflictPolicyStore}'s
 * config, and any app prefs that must survive a reload), so an app no longer re-specifies choices on every call.
 *
 * <p>The whole map persists as a single JSON blob through the {@link WorkspaceStore} settings slot (`loadSettings` /
 * `saveSettings`) — the same opaque-blob boundary the registry uses, and dropped by a factory `reset()`. A corrupt
 * blob reads as empty rather than throwing (mirroring {@link WorkspaceRegistry}). Values are plain strings; encode
 * richer shapes as JSON at the call site (as {@link ConflictPolicyStore} does).
 */

/** The store slice the settings need — just the settings-blob accessors. */
export type SettingsBackingStore = Pick<WorkspaceStore, "loadSettings" | "saveSettings">;

const encoder = new TextEncoder();
const decoder = new TextDecoder();

/** The persisted settings shape (versioned so the blob format can evolve). */
interface SettingsBlob {
  version: 1;
  entries: Record<string, string>;
}

export class SettingsStore {
  constructor(private readonly store: SettingsBackingStore) {}

  /** The value for `key`, or null when it is absent (or the blob is unreadable). */
  async get(key: string): Promise<string | null> {
    const entries = (await this.read()).entries;
    return Object.prototype.hasOwnProperty.call(entries, key) ? entries[key]! : null;
  }

  /** The value for `key`, or `fallback` when it is absent. */
  async getOr(key: string, fallback: string): Promise<string> {
    return (await this.get(key)) ?? fallback;
  }

  /** Whether `key` is present. */
  async has(key: string): Promise<boolean> {
    return (await this.get(key)) !== null;
  }

  /** Stores `value` under `key`, replacing any prior value. */
  async set(key: string, value: string): Promise<void> {
    const blob = await this.read();
    blob.entries[key] = value;
    await this.write(blob);
  }

  /** Removes `key` if present. A missing key is a no-op. */
  async remove(key: string): Promise<void> {
    const blob = await this.read();
    if (Object.prototype.hasOwnProperty.call(blob.entries, key)) {
      delete blob.entries[key];
      await this.write(blob);
    }
  }

  /** The keys currently held, in insertion order. */
  async keys(): Promise<string[]> {
    return Object.keys((await this.read()).entries);
  }

  /** A snapshot of every key/value pair. */
  async entries(): Promise<Record<string, string>> {
    return { ...(await this.read()).entries };
  }

  /** Removes every key. */
  async clear(): Promise<void> {
    await this.write({ version: 1, entries: {} });
  }

  private async read(): Promise<SettingsBlob> {
    const bytes = await this.store.loadSettings();
    if (!bytes) {
      return { version: 1, entries: {} };
    }
    try {
      const parsed = JSON.parse(decoder.decode(bytes)) as Partial<SettingsBlob>;
      const entries = parsed.entries;
      return { version: 1, entries: entries && typeof entries === "object" ? { ...entries } : {} };
    } catch {
      return { version: 1, entries: {} }; // a corrupt blob reads as empty rather than throwing
    }
  }

  private async write(blob: SettingsBlob): Promise<void> {
    await this.store.saveSettings(encoder.encode(JSON.stringify(blob)));
  }
}
