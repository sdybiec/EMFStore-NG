import type { LaunchSpec, ProcessLauncher, ServerProcess } from "../src/process.js";
import type { DesktopHost } from "../src/host.js";

/** A controllable server process: records kills, replays exit to late listeners, and exits on demand. */
export class FakeProcess implements ServerProcess {
  pid: number | undefined = 4242;
  killed = false;
  private listeners: Array<(code: number | null) => void> = [];
  private exitedCode: number | null | undefined;

  onExit(handler: (code: number | null) => void): void {
    if (this.exitedCode !== undefined) {
      handler(this.exitedCode);
    } else {
      this.listeners.push(handler);
    }
  }

  kill(): void {
    this.killed = true;
    this.exit(null);
  }

  /** Simulate the process exiting with `code` (null = killed by signal). */
  exit(code: number | null): void {
    if (this.exitedCode !== undefined) {
      return;
    }
    this.exitedCode = code;
    for (const handler of this.listeners.splice(0)) {
      handler(code);
    }
  }
}

/** A launcher that hands back {@link FakeProcess} instances and records what it was asked to launch. */
export class FakeLauncher implements ProcessLauncher {
  readonly launched: LaunchSpec[] = [];
  readonly processes: FakeProcess[] = [];

  launch(spec: LaunchSpec): ServerProcess {
    this.launched.push(spec);
    const proc = new FakeProcess();
    this.processes.push(proc);
    return proc;
  }

  /** The most recently launched process (undefined if none). */
  get last(): FakeProcess | undefined {
    return this.processes[this.processes.length - 1];
  }
}

/** A fake desktop host recording lifecycle calls, so the app runner is testable without a real shell. */
export class FakeHost implements DesktopHost {
  ready = false;
  openedUrls: string[] = [];
  quitHandlers: Array<() => void | Promise<void>> = [];

  async whenReady(): Promise<void> {
    this.ready = true;
  }

  async openWindow(url: string): Promise<void> {
    this.openedUrls.push(url);
  }

  onQuit(handler: () => void | Promise<void>): void {
    this.quitHandlers.push(handler);
  }

  /** Fire the registered quit handlers, as the shell would on app exit. */
  async quit(): Promise<void> {
    for (const handler of this.quitHandlers) {
      await handler();
    }
  }
}
