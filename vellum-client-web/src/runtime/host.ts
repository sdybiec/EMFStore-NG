import type { MessageEndpoint, RpcRequest, RpcResponse } from "./protocol.js";
import { withWorkspaceWriteLock, type LockManagerLike } from "./locks.js";
import { toWireError } from "../errors.js";

/**
 * The engine surface the worker host dispatches to — the transpiled `VellumEngine`'s `WorkspaceSdk`-shaped verbs, as a
 * method table. Each value is one engine operation; the host calls it with the RPC args and awaits the result. In the
 * browser this is a thin wrapper around the J2CL `VellumEngine` (ADR 0015 phase 2.6); in tests it is a plain object.
 */
export interface EngineHost {
  [method: string]: (...args: unknown[]) => Promise<unknown> | unknown;
}

export interface HostOptions {
  /** Methods that mutate the workspace and must run under its exclusive write lock (checkout, share, commit, …). */
  mutatingMethods?: Iterable<string>;
  /** The workspace id that scopes the write lock; distinct workspaces serialize independently. */
  workspaceId?: string;
  /** Inject a lock manager (tests); defaults to the host's `navigator.locks`. */
  locks?: LockManagerLike;
}

/**
 * Serves an {@link EngineHost} over a {@link MessageEndpoint} (ADR 0015 phase 2): the worker's message loop. Each
 * inbound {@link RpcRequest} is dispatched to the named engine method; a mutating method runs under the workspace write
 * lock (so one writer per workspace across tabs), a read-only method runs directly. The result — or a serialized error —
 * is posted back correlated by `id`. In a real worker, call this once at startup with `endpointFromWorker(self)`.
 *
 * <p>Sketch: this is the orchestration layer. The async storage/network stores (`IndexedDbWorkspaceStore`,
 * `RepositoryEndpoint`) are driven here, outside the synchronous engine — the engine's methods return once the host has
 * pre-loaded what they need and awaited the async I/O around the synchronous merge.
 */
export function serveEngine(endpoint: MessageEndpoint, engine: EngineHost, options: HostOptions = {}): void {
  const mutating = new Set(options.mutatingMethods ?? []);
  const workspaceId = options.workspaceId ?? "default";

  endpoint.onmessage = async (event) => {
    const request = event.data as RpcRequest;
    if (!request || typeof request.id !== "number" || typeof request.method !== "string") {
      return; // not one of our requests — ignore
    }
    try {
      const handler = engine[request.method];
      if (typeof handler !== "function") {
        throw new Error(`unknown engine method: ${request.method}`);
      }
      const invoke = () => Promise.resolve(handler.apply(engine, request.args ?? []));
      const result = mutating.has(request.method)
        ? await withWorkspaceWriteLock(workspaceId, invoke, options.locks)
        : await invoke();
      endpoint.postMessage({ id: request.id, ok: true, result } satisfies RpcResponse);
    } catch (error) {
      const e = error instanceof Error ? error : new Error(String(error));
      // Append the cause chain so a wrapped failure (e.g. a transport NetworkError over a fetch TypeError) stays
      // diagnosable after crossing the worker boundary, where the Error object itself cannot travel.
      const cause = "cause" in e && e.cause ? ` (cause: ${String((e as { cause: unknown }).cause)})` : "";
      // toWireError carries the CLASS and the fields it adds, not just the text: an app on the main thread branches
      // on `instanceof`, and a structured clone of an Error is not an instance of anything.
      const wire = toWireError(e);
      endpoint.postMessage({
        id: request.id,
        ok: false,
        error: { ...wire, message: (wire.message || String(error)) + cause },
      } satisfies RpcResponse);
    }
  };
}
