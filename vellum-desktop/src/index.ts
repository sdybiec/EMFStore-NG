export { SidecarError, ServerNotReadyError, ServerExitedError } from "./errors.js";
export { freeLoopbackPort } from "./port.js";
export { NodeProcessLauncher } from "./process.js";
export type { ServerProcess, LaunchSpec, ProcessLauncher } from "./process.js";
export { httpReadyProbe } from "./health.js";
export type { ReadyProbeDeps, ReadyProbeOptions } from "./health.js";
export { LocalVellumServer, defaultSidecarDeps } from "./sidecar.js";
export type { Credentials, SidecarConfig, RunningServer, SidecarDeps } from "./sidecar.js";
export { startLocalVellum } from "./bootstrap.js";
export type { LocalVellumSession, BootstrapDeps } from "./bootstrap.js";
export { handoffUrl } from "./host.js";
export type { DesktopHost } from "./host.js";
export { runDesktopApp } from "./app.js";
export type { DesktopAppConfig, DesktopSession } from "./app.js";
export { electronHost } from "./electron.js";
export type { ElectronApi } from "./electron.js";
export {
  resolveBundledResources,
  desktopConfigFromResources,
  devCredentials,
  planResourceStaging,
  PackagingError,
  SERVER_MAIN_CLASS,
  DEFAULT_LAYOUT,
} from "./packaging.js";
export type {
  ResourceLayout,
  BundledResources,
  ResolveResourcesOptions,
  DesktopConfigOptions,
  StagedCopy,
  StagingSources,
} from "./packaging.js";
