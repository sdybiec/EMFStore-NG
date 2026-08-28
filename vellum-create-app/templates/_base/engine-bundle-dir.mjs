import { isAbsolute } from "node:path";
import { fileURLToPath } from "node:url";

/**
 * Where the Maven-built J2CL merge-core bundles live, for the `vellum-engine` Vite plugin.
 *
 * `create-vellum-app` pointed this at the Vellum checkout it was run from. Move the app (or the checkout) and this is
 * the one line to fix — the plugin next to it is byte-identical to the one in Vellum's own example apps precisely so
 * that this path is the only local detail.
 *
 * When the engine bundles are missing the app still builds and runs; the offline editor reports itself unavailable
 * and the Vite log says how to build them.
 */
const CHECKOUT_PATH = "__ENGINE_BUNDLE_DIR__";

export const BUNDLE_DIR = isAbsolute(CHECKOUT_PATH)
  ? CHECKOUT_PATH
  : fileURLToPath(new URL(CHECKOUT_PATH, import.meta.url));
