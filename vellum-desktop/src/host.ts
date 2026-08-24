/**
 * The window/lifecycle surface the desktop app runner drives, abstracted from any specific shell. Electron and
 * Tauri each adapt to this three-method seam (see `electronHost`); tests drive it with a fake. This is the same
 * "headless core + thin shell" split the RCP client uses — the orchestration is testable, the shell is a binding.
 */
export interface DesktopHost {
  /** Resolves once the shell is ready to create windows. */
  whenReady(): Promise<void>;
  /** Open the main window at `url`. */
  openWindow(url: string): Promise<void>;
  /** Register a handler to run when the app is quitting (used to stop the sidecar). */
  onQuit(handler: () => void | Promise<void>): void;
}

/**
 * Build the renderer URL, handing the sidecar's base URL to the web UI as a `vellumBase` query parameter. The UI
 * reads it (e.g. as the pre-filled server field) and authenticates itself against the local server — the session
 * is minted in the renderer, never passed through the URL.
 */
export function handoffUrl(uiUrl: string, baseUrl: string): string {
  const url = new URL(uiUrl);
  url.searchParams.set("vellumBase", baseUrl);
  return url.toString();
}
