import { describe, expect, it } from "vitest";
import { join } from "node:path";
import {
  resolveBundledResources,
  desktopConfigFromResources,
  devCredentials,
  planResourceStaging,
  PackagingError,
  SERVER_MAIN_CLASS,
  DEFAULT_LAYOUT,
} from "../src/packaging.js";

const ROOT = "/opt/Vellum/resources";
const allPresent = () => true;

describe("resolveBundledResources", () => {
  it("resolves the JRE, server lib, and SPA under the resources root (posix)", () => {
    const r = resolveBundledResources({ resourcesPath: ROOT, platform: "linux", exists: allPresent });
    expect(r.javaBin).toBe(join(ROOT, "jre", "bin", "java"));
    expect(r.serverLib).toBe(join(ROOT, "server", "lib"));
    expect(r.uiIndex).toBe(join(ROOT, "ui", "index.html"));
  });

  it("uses java.exe on Windows", () => {
    const r = resolveBundledResources({ resourcesPath: ROOT, platform: "win32", exists: allPresent });
    expect(r.javaBin).toBe(join(ROOT, "jre", "bin", "java.exe"));
  });

  it("honours a custom layout", () => {
    const r = resolveBundledResources({
      resourcesPath: ROOT,
      platform: "linux",
      exists: allPresent,
      layout: { jre: "runtime", server: "vellum", ui: "app" },
    });
    expect(r.javaBin).toBe(join(ROOT, "runtime", "bin", "java"));
    expect(r.serverLib).toBe(join(ROOT, "vellum", "lib"));
    expect(r.uiIndex).toBe(join(ROOT, "app", "index.html"));
  });

  it("throws naming every missing resource", () => {
    const onlyJava = (p: string) => p === join(ROOT, "jre", "bin", "java");
    let err: unknown;
    try {
      resolveBundledResources({ resourcesPath: ROOT, platform: "linux", exists: onlyJava });
    } catch (e) {
      err = e;
    }
    expect(err).toBeInstanceOf(PackagingError);
    expect((err as Error).message).toMatch(/server dist lib/);
    expect((err as Error).message).toMatch(/SPA entry/);
    expect((err as Error).message).not.toMatch(/bundled JRE/); // java was present
  });
});

describe("desktopConfigFromResources", () => {
  const resources = {
    javaBin: join(ROOT, "jre", "bin", "java"),
    serverLib: join(ROOT, "server", "lib"),
    uiIndex: join(ROOT, "ui", "index.html"),
  };

  it("launches the bundled JRE against the dist classpath wildcard, serving the SPA from the server origin", () => {
    const config = desktopConfigFromResources(resources, { credentials: { username: "u", password: "p" } });
    expect(config.sidecar.command).toBe(resources.javaBin);
    expect(config.sidecar.args).toEqual(["-cp", join(ROOT, "server", "lib", "*"), SERVER_MAIN_CLASS]);
    expect(config.sidecar.credentials).toEqual({ username: "u", password: "p" });
    // The server serves the SPA: no file:// uiUrl (the shell loads the server origin), and VELLUM_UI_DIR points at ui/.
    expect(config.uiUrl).toBeUndefined();
    expect(config.sidecar.env?.VELLUM_UI_DIR).toBe(join(ROOT, "ui"));
    // The realtime features the SPA consumes are turned on (presence needs the auto-selected Jetty provider).
    expect(config.sidecar.env?.VELLUM_EVENTS_ENABLED).toBe("true");
    expect(config.sidecar.env?.VELLUM_PRESENCE_ENABLED).toBe("true");
  });

  it("prepends JVM args and merges the desktop env after caller env", () => {
    const config = desktopConfigFromResources(resources, {
      credentials: { username: "u", password: "p" },
      jvmArgs: ["-Xmx512m"],
      env: { VELLUM_DB_URL: "jdbc:h2:mem:test" },
    });
    expect(config.sidecar.args?.[0]).toBe("-Xmx512m");
    expect(config.sidecar.args?.slice(1, 3)).toEqual(["-cp", join(ROOT, "server", "lib", "*")]);
    expect(config.sidecar.env).toEqual({
      VELLUM_DB_URL: "jdbc:h2:mem:test",
      VELLUM_UI_DIR: join(ROOT, "ui"),
      VELLUM_EVENTS_ENABLED: "true",
      VELLUM_PRESENCE_ENABLED: "true",
    });
  });

  it("threads parentPid onto the sidecar for parent-death reaping (and omits it when absent)", () => {
    const withPid = desktopConfigFromResources(resources, {
      credentials: { username: "u", password: "p" },
      parentPid: 9931,
    });
    expect(withPid.sidecar.parentPid).toBe(9931);

    const without = desktopConfigFromResources(resources, { credentials: { username: "u", password: "p" } });
    expect(without.sidecar.parentPid).toBeUndefined();
  });
});

describe("devCredentials", () => {
  it("mints a single-user loopback credential from the injected random", () => {
    expect(devCredentials(() => "abc123")).toEqual({ username: "vellum", password: "abc123" });
  });
  it("has a deterministic non-crypto fallback", () => {
    expect(devCredentials().username).toBe("vellum");
    expect(typeof devCredentials().password).toBe("string");
  });
});

describe("planResourceStaging", () => {
  it("plans the three payload directory copies into the default layout", () => {
    const plan = planResourceStaging(
      { jreDir: "/jdk/jre", serverDir: "/build/vellum-server", uiDir: "/spa/dist" },
      "/stage/resources",
    );
    expect(plan).toEqual([
      { from: "/jdk/jre", to: join("/stage/resources", DEFAULT_LAYOUT.jre), kind: "dir" },
      { from: "/build/vellum-server", to: join("/stage/resources", DEFAULT_LAYOUT.server), kind: "dir" },
      { from: "/spa/dist", to: join("/stage/resources", DEFAULT_LAYOUT.ui), kind: "dir" },
    ]);
  });
});

describe("jlink-runtime.mjs run as a script", () => {
  it("knows it was invoked directly from a Windows path, which a string comparison with file:// never did", async () => {
    // @ts-expect-error - a plain .mjs build script; no types are published for it.
    const { invokedDirectly } = await import("../scripts/jlink-runtime.mjs");
    const { pathToFileURL } = await import("node:url");
    const windows = (path: string) => pathToFileURL(path, { windows: true }).href;
    const script = "D:\\a\\EMFStore-NG\\vellum-desktop\\scripts\\jlink-runtime.mjs";
    const url = "file:///D:/a/EMFStore-NG/vellum-desktop/scripts/jlink-runtime.mjs";
    expect(`file://${script}`).not.toBe(url); // the comparison the script used to make
    expect(invokedDirectly(url, script, windows)).toBe(true);
    expect(invokedDirectly(url, "D:\\a\\elsewhere\\other.mjs", windows)).toBe(false);
    expect(invokedDirectly(url, undefined, windows)).toBe(false);
  });

  it("does its work when run directly: with no output directory it says how to call it and exits 2", async () => {
    const { spawnSync } = await import("node:child_process");
    const { fileURLToPath } = await import("node:url");
    const script = fileURLToPath(new URL("../scripts/jlink-runtime.mjs", import.meta.url));
    const run = spawnSync(process.execPath, [script], { encoding: "utf8" });
    // Exit 0 with nothing printed is what the silent no-op looked like.
    expect(run.status).toBe(2);
    expect(run.stderr).toContain("usage: node scripts/jlink-runtime.mjs <outputDir>");
  });
});
