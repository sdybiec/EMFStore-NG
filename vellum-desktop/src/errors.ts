/** Base for every failure the desktop sidecar surfaces. */
export class SidecarError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "SidecarError";
  }
}

/** The sidecar server never answered HTTP within the readiness budget. */
export class ServerNotReadyError extends SidecarError {
  readonly lastError: unknown;
  constructor(message: string, lastError?: unknown) {
    super(message);
    this.name = "ServerNotReadyError";
    this.lastError = lastError;
  }
}

/** The sidecar process exited before it became ready — a crash-on-boot (bad config, port clash, missing JVM). */
export class ServerExitedError extends SidecarError {
  readonly code: number | null;
  constructor(code: number | null) {
    super(`sidecar server exited (code ${code}) before it became ready`);
    this.name = "ServerExitedError";
    this.code = code;
  }
}
