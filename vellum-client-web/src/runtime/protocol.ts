/**
 * The message protocol between the main thread and the Web Worker that hosts the offline engine (ADR 0015 phase 2).
 * A minimal Promise-based RPC: the main thread posts a {@link RpcRequest} (a correlated method call), the worker runs it
 * against the engine and posts back an {@link RpcResponse}. Errors cross the boundary as a
 * {@link import("../errors.js").WireError} — the class by name plus the fields that class adds — and are rebuilt on
 * the main thread, so a caller sees a rejected promise carrying a real typed error, not a silent postMessage.
 */
import type { WireError } from "../errors.js";

/** A method call sent to the worker. `id` correlates the reply; `method`/`args` name the engine call. */
export interface RpcRequest {
  id: number;
  method: string;
  args: unknown[];
}

/** The worker's reply to one {@link RpcRequest}. */
export type RpcResponse =
  | { id: number; ok: true; result: unknown }
  | { id: number; ok: false; error: WireError };

/**
 * The narrow slice of a `Worker` / worker global / `MessagePort` the RPC needs: post a message, and be handed each
 * inbound message's `data`. Both the main-thread proxy and the worker host are written against this, so they can be
 * driven by a real `Worker` in the browser or an in-memory {@link loopback} in tests.
 */
export interface MessageEndpoint {
  postMessage(message: unknown): void;
  onmessage: ((event: { data: unknown }) => void) | null;
}

/** The `postMessage` + `addEventListener('message')` surface of a real `Worker` or the worker's own global scope. */
export interface WorkerLike {
  postMessage(message: unknown): void;
  addEventListener(type: "message", listener: (event: { data: unknown }) => void): void;
}

/**
 * Adapts a real `Worker` (from the main thread) or the worker's global scope (`self`, inside the worker) to a
 * {@link MessageEndpoint}. Uses `addEventListener` so it never clobbers another listener the host may have set.
 */
export function endpointFromWorker(worker: WorkerLike): MessageEndpoint {
  const endpoint: MessageEndpoint = { postMessage: (m) => worker.postMessage(m), onmessage: null };
  worker.addEventListener("message", (event) => endpoint.onmessage?.({ data: event.data }));
  return endpoint;
}

/**
 * A pair of connected in-memory endpoints (a stand-in for the main↔worker channel), so the runtime can be exercised in
 * one process without a real `Worker`. A message posted to one is delivered to the other's `onmessage` on a microtask,
 * mirroring postMessage's asynchronous, ordered delivery.
 */
export function loopback(): [MessageEndpoint, MessageEndpoint] {
  const left: MessageEndpoint = { onmessage: null, postMessage: (m) => queueMicrotask(() => right.onmessage?.({ data: m })) };
  const right: MessageEndpoint = { onmessage: null, postMessage: (m) => queueMicrotask(() => left.onmessage?.({ data: m })) };
  return [left, right];
}
