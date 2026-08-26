/**
 * Opt-in **session persistence** for the browser client (ADR 0016 phase 4) — the counterpart to the Java kit's
 * `CredentialStore`, adapted to the browser's threat model. The default is **no persistence**: `VellumClient` holds
 * the session id in memory only, and `useSession(id)` already lets an app restore one it kept itself. This seam gives
 * that "kept it myself" a first-class, pluggable home so it is deliberate rather than ad hoc.
 *
 * <p><b>Security — read before enabling.</b> A persisted session id is a **bearer token**: whoever can read it can act
 * as the user until the server expires it. Web Storage is readable by any script on the origin, so persisting here
 * widens the blast radius of an XSS. Enable it only with eyes open, and prefer the mitigations baked into the choices
 * below:
 * <ul>
 *   <li>Persist the <b>session id</b>, never the password — a token the server can revoke, not a reusable credential.</li>
 *   <li>Keep server sessions <b>short-lived</b>; treat a restored id as a hint, re-validated by the first call.</li>
 *   <li>On a <b>shared device</b>, back the store with <code>sessionStorage</code> (cleared when the tab closes), not
 *       <code>localStorage</code>.</li>
 *   <li>Always {@link SessionStore.clear} on logout — the atomic {@code signOut} of the wider `WorkspaceAdmin`.</li>
 * </ul>
 */

/** The persisted session: the id (a bearer token) plus the server it belongs to and, optionally, the display username. */
export interface StoredSession {
  sessionId: string;
  /** The server base URL the session authenticated against — restore only matches the same origin. */
  baseUrl?: string;
  /** The signed-in username, for a "resume as …" hint. Not a credential. */
  username?: string;
}

/** The persistence seam. The default `VellumClient` uses none; an app opts in by constructing one of these. */
export interface SessionStore {
  /** The persisted session, or null when none is stored (or it is unreadable). */
  load(): Promise<StoredSession | null>;
  /** Persists the session, replacing any prior one. */
  save(session: StoredSession): Promise<void>;
  /** Removes the persisted session. Idempotent. */
  clear(): Promise<void>;
}

/** An ephemeral, in-memory {@link SessionStore} — for tests and non-persistent hosts (survives nothing). */
export class MemorySessionStore implements SessionStore {
  private stored: StoredSession | null = null;

  async load(): Promise<StoredSession | null> {
    return this.stored ? { ...this.stored } : null;
  }

  async save(session: StoredSession): Promise<void> {
    this.stored = { ...session };
  }

  async clear(): Promise<void> {
    this.stored = null;
  }
}

/** The minimal Web Storage surface {@link WebStorageSessionStore} uses — `localStorage` / `sessionStorage` satisfy it. */
export interface StorageLike {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

/** The default storage key the persisted session is written under. */
export const DEFAULT_SESSION_KEY = "vellum.session";

/**
 * A {@link SessionStore} over Web Storage — pass `sessionStorage` (cleared on tab close; the shared-device choice) or
 * `localStorage` (persists across restarts). Read the security note on this module before choosing `localStorage`. All
 * access is guarded, so a storage failure (private mode, quota, disabled cookies) degrades to "nothing stored" rather
 * than throwing.
 */
export class WebStorageSessionStore implements SessionStore {
  constructor(
    private readonly storage: StorageLike,
    private readonly key: string = DEFAULT_SESSION_KEY,
  ) {}

  async load(): Promise<StoredSession | null> {
    let raw: string | null;
    try {
      raw = this.storage.getItem(this.key);
    } catch {
      return null;
    }
    if (!raw) return null;
    try {
      const parsed = JSON.parse(raw) as Partial<StoredSession>;
      return typeof parsed.sessionId === "string" ? (parsed as StoredSession) : null;
    } catch {
      return null; // a corrupt entry reads as nothing stored
    }
  }

  async save(session: StoredSession): Promise<void> {
    try {
      this.storage.setItem(this.key, JSON.stringify(session));
    } catch {
      /* best-effort: an in-memory login still works this session even if it cannot be persisted */
    }
  }

  async clear(): Promise<void> {
    try {
      this.storage.removeItem(this.key);
    } catch {
      /* best-effort */
    }
  }
}

/** The slice of {@link VellumClient} the session helpers drive. */
interface SessionClient {
  session(): string | null;
  useSession(sessionId: string | null): void;
  baseUrl(): string;
}

/**
 * Persists the client's current session into `store` (call after a successful `login`). Records the base URL so a
 * later {@link restoreSession} only adopts it against the same server, and an optional `username` hint. No-op (returns
 * false) if the client has no session.
 */
export async function rememberSession(
  store: SessionStore,
  client: SessionClient,
  extra: { username?: string } = {},
): Promise<boolean> {
  const sessionId = client.session();
  if (!sessionId) return false;
  await store.save({
    sessionId,
    baseUrl: client.baseUrl(),
    ...(extra.username !== undefined ? { username: extra.username } : {}),
  });
  return true;
}

/**
 * Restores a persisted session into the client (call on boot before other calls): loads it, and — only if it targets
 * the **same** server the client is opened against — adopts it via `useSession`. Returns the restored session, or null
 * when there is nothing to restore or it belongs to a different origin. The adopted id is a *hint*; the first
 * authenticated call re-validates it, and a 401 should trigger a fresh login.
 */
export async function restoreSession(store: SessionStore, client: SessionClient): Promise<StoredSession | null> {
  const stored = await store.load();
  if (!stored) return null;
  if (stored.baseUrl !== undefined && stored.baseUrl !== client.baseUrl()) {
    return null; // a token for a different server — never cross-adopt it
  }
  client.useSession(stored.sessionId);
  return stored;
}
