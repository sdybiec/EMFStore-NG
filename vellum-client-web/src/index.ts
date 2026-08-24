export { VellumClient } from "./client.js";
export type { VellumClientOptions, Readiness } from "./client.js";
export { VellumTransport } from "./transport.js";
export type { FetchLike, TransportOptions, RequestOptions } from "./transport.js";
export { RepositoryGateway, AclGateway, HistoryGateway } from "./gateways.js";
export { RepositoryEndpoint } from "./endpoint.js";
export type {
  CommitReceipt,
  CommitOptions,
  WireChangePackage,
  WireLogMessage,
  WireOperations,
  WireLockToken,
} from "./endpoint.js";
export { Realtime, toWebSocketUrl } from "./realtime.js";
export type { EventSourceFactory, WebSocketFactory, RealtimeOptions } from "./realtime.js";
export { PROTOCOL_VERSION } from "./version.js";
export { MemoryPendingLogStore, encodeHeader, decodeHeader } from "./pending/store.js";
export type { PendingLogStore, PendingLogHeader } from "./pending/store.js";
export { OpfsPendingLogStore, opfsSyncAccessSupported } from "./pending/opfs.js";
export { encodeRecord, decodeAll } from "./pending/records.js";
export { MemoryWorkspaceStore } from "./workspace/store.js";
export type { WorkspaceStore } from "./workspace/store.js";
export { IndexedDbWorkspaceStore, indexedDbSupported } from "./workspace/indexeddb.js";
export type { RemoteRole, Grants, ProjectDetails, VersionSummary, StreamTicket } from "./types.js";
export {
  VellumError,
  AuthError,
  ForbiddenError,
  NotFoundError,
  ConflictError,
  QuotaError,
  UnavailableError,
  ValidationError,
  LockUnavailableError,
  PayloadTooLargeError,
  NetworkError,
} from "./errors.js";
