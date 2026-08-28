/**
 * Dev mode: the diagnostics panel is opt-in, so a production bundle never renders it and never records. `?dev`
 * turns it on against any build; a `vite dev` server has it on by default.
 */
export function devMode(): boolean {
  if (typeof window !== "undefined" && new URLSearchParams(window.location.search).has("dev")) return true;
  return Boolean((import.meta as { env?: { DEV?: boolean } }).env?.DEV);
}
