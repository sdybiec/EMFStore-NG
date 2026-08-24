/**
 * Stages the three bundled payloads — a JRE, the vellum-server dist, and the production SPA — into ./resources/{jre,
 * server,ui} before `electron-builder` runs (ADR 0015 phase 5). electron-builder's `extraResources` then places them at
 * the packaged app's `process.resourcesPath`, exactly where `packaging.ts`'s `resolveBundledResources()` looks.
 *
 *   node scripts/stage-resources.mjs <jreDir> <serverDistDir> <spaBuildDir>
 *
 * Example (from repo root, after building the server dist and the SPA):
 *   node vellum-desktop/scripts/stage-resources.mjs \
 *     "$JAVA_HOME" \
 *     repository-dist/target/vellum-server \
 *     vellum-example-spa/dist
 *
 * The inputs are real artifacts (a JRE — ideally a `jlink` runtime trimmed to the server's modules — the packaged
 * server dist, and the built SPA), so this runs as part of the packaging toolchain step, not the headless test build.
 * The copy layout mirrors `planResourceStaging()` in `src/packaging.ts` (which is unit-tested).
 */
import { cp, mkdir, rm, writeFile, access } from "node:fs/promises";
import { join, resolve } from "node:path";

const [jreDir, serverDir, uiDir] = process.argv.slice(2);
if (!jreDir || !serverDir || !uiDir) {
  console.error("usage: node scripts/stage-resources.mjs <jreDir> <serverDistDir> <spaBuildDir>");
  process.exit(2);
}

async function requireDir(path, label) {
  try {
    await access(path);
  } catch {
    console.error(`missing ${label}: ${path}`);
    process.exit(2);
  }
}

await requireDir(jreDir, "JRE directory");
await requireDir(serverDir, "server dist directory");
await requireDir(join(serverDir, "lib"), "server dist lib/ (is this the vellum-server dist?)");
await requireDir(uiDir, "SPA build directory");
await requireDir(join(uiDir, "index.html"), "SPA index.html");

const root = resolve("resources");
await rm(root, { recursive: true, force: true });
await mkdir(root, { recursive: true });

const copies = [
  [jreDir, "jre"],
  [serverDir, "server"],
  [uiDir, "ui"],
];
for (const [from, to] of copies) {
  await cp(from, join(root, to), { recursive: true });
  console.log(`staged ${to}  ←  ${from}`);
}

await writeFile(
  join(root, "resources-manifest.json"),
  JSON.stringify({ jre: jreDir, server: serverDir, ui: uiDir, stagedAt: new Date().toISOString() }, null, 2),
);
console.log(`\nresources staged under ${root} — run \`npx electron-builder --config electron-builder.yml\` next.`);
