import { VellumClient } from "../dist/index.js";

/**
 * The browser side of the **declaration publish path** exercise, against a live Vellum server.
 *
 * ## The gap this closes
 *
 * Partition-scoped reads were built in four steps, tested, and dormant on every running server: nothing could
 * publish the fragmenting half of a declaration, so `declarationFingerprint` was always empty and every scoped
 * read declined. The publish route fixed that, and its browser half was then proven **in shape and not in
 * traffic** — five wire-shape tests against a mock, with the live coverage all in Java.
 *
 * So this drives the whole arc from real Chromium against the real server: a project is unscoped, a declaration
 * is published, a commit lands under it, and the same member now scopes. The ordering is the point — publishing
 * does not re-partition history, so the version committed *before* the publish must still decline while the head
 * scopes.
 */

interface DeclarationConfig {
  serverUrl: string;
  username: string;
  password: string;
  projectId: string;
  branch: string;
  /** A non-root member of the wanted partition, so the server has to name the real root. */
  member: string;
  /** The partition root `member` belongs to. */
  expectedRoot: string;
  containment: string;
  fragmenting: string;
}

/** The catalogue this exercise publishes: one root, three releases, two tracks each. */
function catalogue() {
  const elements: unknown[] = [
    {
      id: "catalogue",
      type: "Catalogue",
      attributes: {},
      references: { releases: ["release-0", "release-1", "release-2"] },
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    },
  ];
  for (let r = 0; r < 3; r++) {
    elements.push({
      id: `release-${r}`,
      type: "Release",
      attributes: {},
      references: { contains: [`r${r}-t0`, `r${r}-t1`] },
      maps: {},
      featureMaps: {},
      multiAttributes: {},
    });
    for (let t = 0; t < 2; t++) {
      elements.push({
        id: `r${r}-t${t}`,
        type: "Track",
        attributes: { title: { k: "s", v: `track ${t} of release ${r}` } },
        references: {},
        maps: {},
        featureMaps: {},
        multiAttributes: {},
      });
    }
  }
  return { elements };
}

/** One attribute edit, so a new version — and so a new snapshot — is written. */
async function touch(client: any, projectId: string, branch: string, value: string): Promise<string> {
  const co = await client.endpoint.checkout(projectId, branch);
  const log = { author: "e2e", timestamp: null, message: `touch ${value}` };
  const op = { op: "attribute", element: "r0-t0", feature: "title", oldValue: null, newValue: { k: "s", v: value } };
  const receipt = await client.endpoint.commit(
    projectId, branch, co.version, { operations: [op], logMessage: log }, log);
  return receipt.version;
}

/**
 * Returns the observations the runner asserts on. Deliberately a record of *what the server said* at each step
 * rather than booleans: a failing run then prints the actual answers, and a scoped read that came back unscoped
 * for the wrong reason is distinguishable from one that came back unscoped for the right one.
 */
async function runDeclaration(cfg: DeclarationConfig) {
  const client: any = VellumClient.open(cfg.serverUrl);
  await client.login(cfg.username, cfg.password);
  const endpoint = client.endpoint;
  const log = { author: "e2e", timestamp: null, message: "shared" };

  await endpoint.share(cfg.projectId, catalogue(), log);

  // ---- before: the dormancy, from the browser
  const before = await endpoint.declaration(cfg.projectId);
  const undeclaredVersion = await touch(client, cfg.projectId, cfg.branch, "before");
  const unscoped = await endpoint.checkoutPartition(cfg.projectId, { branch: cfg.branch }, cfg.member);

  // ---- the publish, and reading it back
  const published = await endpoint.setDeclaration(cfg.projectId, cfg.containment, cfg.fragmenting);
  const readBack = await endpoint.declaration(cfg.projectId);

  // ---- after: one commit under the declaration, then the same member scopes
  await touch(client, cfg.projectId, cfg.branch, "after");
  const scoped = await endpoint.checkoutPartition(cfg.projectId, { branch: cfg.branch }, cfg.member);

  // ---- history is not re-partitioned: the pre-declaration version still declines
  const historical = await endpoint.checkoutPartition(
    cfg.projectId, { version: undeclaredVersion }, cfg.member);

  // ---- retracting one half returns later commits to unscoped
  const retracted = await endpoint.setDeclaration(cfg.projectId, cfg.containment, null);
  await touch(client, cfg.projectId, cfg.branch, "retracted");
  const afterRetraction = await endpoint.checkoutPartition(
    cfg.projectId, { branch: cfg.branch }, cfg.member);

  return {
    before,
    unscoped,
    published,
    readBack,
    scoped: scoped.scoped
      ? {
          scoped: true,
          root: scoped.root,
          members: scoped.project.elements.length,
          snapshotElementCount: scoped.snapshotElementCount,
          declaration: scoped.declaration,
          version: scoped.version,
        }
      : scoped,
    historical,
    retracted,
    afterRetraction,
  };
}

declare global {
  interface Window {
    runDeclaration: typeof runDeclaration;
  }
}

window.runDeclaration = runDeclaration;
