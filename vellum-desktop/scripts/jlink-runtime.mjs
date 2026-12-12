/**
 * jlink a minimal Java runtime for the bundled Vellum server (ADR 0015 phase 5). The installer bundles a JRE, not the
 * full JDK; this produces a small, self-contained runtime trimmed to the modules the server actually needs.
 *
 *   node scripts/jlink-runtime.mjs <outputDir>
 *
 * `jlink` is located from `JAVA_HOME` (falling back to `PATH`), so on a CI runner this links the runtime for **that
 * runner's OS** — the macOS job produces a darwin runtime, the Windows job a win32 runtime, the Linux job a linux one.
 * That is why the installer build must run on each target OS: a `jlink` runtime is native to the JDK that produced it
 * and cannot be cross-linked without the target platform's `jmods`.
 *
 * The module set was derived with `jdeps --print-module-deps` on the server dist and widened to `java.se` plus the
 * `jdk.*` crypto / reflection / http / naming modules the Jetty + TLS + JNDI paths reach reflectively (which `jdeps`
 * under `--ignore-missing-deps` does not see). It is verified sufficient: the trimmed runtime launches the real
 * `ServerLauncher` and the server answers HTTP.
 */
import { spawnSync } from "node:child_process";
import { rmSync, existsSync } from "node:fs";
import { join } from "node:path";
import { pathToFileURL } from "node:url";

/** Trimmed to the server's needs; see the module note above. `java.se` aggregates every Java SE module. */
export const SERVER_MODULES = [
  "java.se",
  "jdk.httpserver",
  "jdk.net",
  "jdk.crypto.ec",
  "jdk.crypto.cryptoki",
  "jdk.unsupported",
  "jdk.zipfs",
  "jdk.management",
  "jdk.naming.dns",
];

/** Resolves the `jlink` executable from `JAVA_HOME`, falling back to a bare `jlink` on `PATH`. */
export function jlinkBin() {
  const home = process.env.JAVA_HOME;
  if (home) {
    const bin = join(home, "bin", process.platform === "win32" ? "jlink.exe" : "jlink");
    if (existsSync(bin)) return bin;
  }
  return process.platform === "win32" ? "jlink.exe" : "jlink";
}

/** Runs `jlink` into `outputDir` (removing any prior output first). Returns the output dir. */
export function jlinkRuntime(outputDir) {
  rmSync(outputDir, { recursive: true, force: true });
  const args = [
    "--add-modules",
    SERVER_MODULES.join(","),
    "--strip-debug",
    "--no-header-files",
    "--no-man-pages",
    "--compress=zip-6",
    "--output",
    outputDir,
  ];
  const res = spawnSync(jlinkBin(), args, { stdio: "inherit" });
  if (res.status !== 0) {
    throw new Error(`jlink failed (exit ${res.status ?? "signal " + res.signal})`);
  }
  return outputDir;
}

/**
 * Whether the module at `metaUrl` is the script Node was started with (`argv1`), rather than an import.
 *
 * The comparison has to go through `pathToFileURL`. Written as `metaUrl === "file://" + argv1` it holds on Linux
 * and macOS and is never true on Windows, where the path is `D:\a\…\jlink-runtime.mjs` and the URL is
 * `file:///D:/a/…/jlink-runtime.mjs`. That is how this script came to exit 0 on a Windows runner having linked
 * nothing: the first time the installer workflow ran, 2026-12-12, the next step found no runtime to stage.
 */
export function invokedDirectly(metaUrl, argv1, toUrl = (path) => pathToFileURL(path).href) {
  return typeof argv1 === "string" && metaUrl === toUrl(argv1);
}

// Run when invoked directly (not when imported by a test).
if (invokedDirectly(import.meta.url, process.argv[1])) {
  const out = process.argv[2];
  if (!out) {
    console.error("usage: node scripts/jlink-runtime.mjs <outputDir>");
    process.exit(2);
  }
  jlinkRuntime(out);
  console.log(`jlink runtime → ${out}`);
}
