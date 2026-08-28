#!/usr/bin/env node
import { relative } from "node:path";
import { ScaffoldError, scaffold } from "../src/scaffold.mjs";

/**
 * `create-vellum-app` — scaffold an offline-first Vellum SPA.
 *
 * Flags only, no prompts. A `create-*` tool that interrogates the terminal cannot be run from a script, a CI job or a
 * test, and the prompts are the part that would go unexercised; every option here has a defensible default instead.
 */

const USAGE = `
create-vellum-app <directory> [options]

  --framework <react|svelte|vue>  UI framework for the generated app        (default: react)
  --name <app-name>               package + IndexedDB name                  (default: the directory name)
  --server <url>                  Vellum server the login form pre-fills    (default: https://localhost:8443)
  --force                         overwrite <directory> if it exists
  -h, --help                      show this

Example:
  npx create-vellum-app my-notes --framework svelte --server https://vellum.internal
`;

/** Parses argv into options, failing loudly on an unknown flag rather than silently ignoring it. */
function parse(argv) {
  const options = { framework: "react", force: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === "-h" || arg === "--help") return { help: true };
    else if (arg === "--force") options.force = true;
    else if (arg === "--framework") options.framework = argv[++i];
    else if (arg === "--name") options.appName = argv[++i];
    else if (arg === "--server") options.serverUrl = argv[++i];
    else if (arg.startsWith("-")) throw new ScaffoldError(`unknown option: ${arg}`);
    else if (options.target) throw new ScaffoldError(`unexpected extra argument: ${arg}`);
    else options.target = arg;
  }
  if (!options.target) throw new ScaffoldError("a target directory is required");
  return options;
}

try {
  const options = parse(process.argv.slice(2));
  if (options.help) {
    process.stdout.write(`${USAGE.trim()}\n`);
    process.exit(0);
  }
  const { target, framework, files } = scaffold(options);
  // Print whatever reads better: a relative path when the app landed under the cwd, the absolute one otherwise.
  const rel = relative(process.cwd(), target);
  const where = rel === "" ? "." : rel.startsWith("..") ? target : rel;
  process.stdout.write(
    `Created a ${framework} Vellum app in ${where} (${files.length} files).\n\n` +
      `Next:\n` +
      `  1. build the offline engine (once per checkout):\n` +
      `     mvn -Pweb-engine-mergecore -pl vellum-engine-mergecore package -DskipTests\n` +
      `  2. cd ${where} && npm install\n` +
      `  3. npm run dev\n\n` +
      `${where}/README.md has the rest, including what to do when the engine bundle is missing.\n`,
  );
} catch (err) {
  if (err instanceof ScaffoldError) {
    process.stderr.write(`create-vellum-app: ${err.message}\n\nRun with --help for usage.\n`);
    process.exit(2);
  }
  throw err;
}
