import type { MessageEndpoint, RpcRequest, RpcResponse } from "./protocol.js";
import { fromWireError } from "../errors.js";

/**
 * The main-thread proxy to the engine running in the Web Worker (ADR 0015 phase 2). Turns each {@link call} into a
 * correlated {@link RpcRequest}, tracks the pending promise, and resolves/rejects it when the matching
 * {@link RpcResponse} arrives — so worker-hosted operations look like ordinary async calls. An error raised in the
 * worker is rethrown here as its own class, rebuilt from the wire by {@link fromWireError}: `instanceof` works across
 * the boundary, which it cannot for a structured clone.
 *
 * <p>Sketch: this is the generic RPC surface. Typed convenience verbs mirroring `WorkspaceSdk`
 * (`login`, `checkout`, `commit`, `update`, …) are thin wrappers over {@link call} added as the engine surface lands;
 * {@link login} and {@link commit} below are illustrative.
 */
export class WorkspaceClient {
  private sequence = 0;
  private readonly pending = new Map<number, { resolve: (value: unknown) => void; reject: (reason: Error) => void }>();

  constructor(private readonly endpoint: MessageEndpoint) {
    endpoint.onmessage = (event) => this.receive(event.data as RpcResponse);
  }

  /** Invokes an engine method in the worker and resolves with its result (or rejects with the worker's error). */
  call<T = unknown>(method: string, ...args: unknown[]): Promise<T> {
    const id = ++this.sequence;
    return new Promise<T>((resolve, reject) => {
      this.pending.set(id, { resolve: resolve as (value: unknown) => void, reject });
      this.endpoint.postMessage({ id, method, args } satisfies RpcRequest);
    });
  }

  /** Rejects every in-flight call (e.g. the worker terminated). */
  dispose(reason = "worker client disposed"): void {
    for (const waiter of this.pending.values()) {
      waiter.reject(new Error(reason));
    }
    this.pending.clear();
  }

  // ---- illustrative typed verbs (thin wrappers over call) --------------------------------------------------------

  /** Authenticate and open a session (a read-mostly op; no workspace write lock). */
  login(username: string, password: string): Promise<string> {
    return this.call<string>("login", username, password);
  }

  /** Optimistic commit — a mutating op the worker runs under the workspace write lock. */
  commit(projectId: string, branch: string, expectedBase: string): Promise<{ version: string; branch: string; sequence: number }> {
    return this.call("commit", projectId, branch, expectedBase);
  }

  private receive(response: RpcResponse): void {
    if (!response || typeof response.id !== "number") {
      return;
    }
    const waiter = this.pending.get(response.id);
    if (!waiter) {
      return;
    }
    this.pending.delete(response.id);
    if (response.ok) {
      waiter.resolve(response.result);
    } else {
      // Rebuild the class, not just the text: an app branches on `instanceof LeaseExpiredError`, and a structured
      // clone of an Error arrives with Object's prototype, matching nothing.
      waiter.reject(fromWireError(response.error));
    }
  }
}
