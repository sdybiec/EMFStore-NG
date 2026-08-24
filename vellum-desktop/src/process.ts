import { spawn } from "node:child_process";
import type { SpawnOptions } from "node:child_process";

/** A launched server process, reduced to the three things the sidecar supervisor needs. */
export interface ServerProcess {
  /** The OS process id, or `undefined` if the spawn failed synchronously. */
  readonly pid: number | undefined;
  /** Register a callback fired once when the process exits (`code` is `null` when killed by signal). */
  onExit(handler: (code: number | null) => void): void;
  /** Ask the process to terminate. */
  kill(): void;
}

/** What to launch: the server command, its arguments, and the environment it reads its config from. */
export interface LaunchSpec {
  readonly command: string;
  readonly args: readonly string[];
  readonly env: Readonly<Record<string, string>>;
  readonly cwd?: string;
}

/** The seam the sidecar spawns through — real over `child_process` in production, a fake in tests. */
export interface ProcessLauncher {
  launch(spec: LaunchSpec): ServerProcess;
}

/** The default launcher over Node's `child_process.spawn`, inheriting stdio so server logs reach the shell console. */
export class NodeProcessLauncher implements ProcessLauncher {
  launch(spec: LaunchSpec): ServerProcess {
    const options: SpawnOptions = {
      env: { ...process.env, ...spec.env },
      stdio: "inherit",
    };
    if (spec.cwd !== undefined) {
      options.cwd = spec.cwd;
    }
    const child = spawn(spec.command, [...spec.args], options);
    return {
      get pid(): number | undefined {
        return child.pid;
      },
      onExit(handler: (code: number | null) => void): void {
        child.once("exit", (code) => handler(code));
      },
      kill(): void {
        child.kill();
      },
    };
  }
}
