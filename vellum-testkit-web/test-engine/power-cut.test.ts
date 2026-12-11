import { describe, expect, it } from "vitest";
import { powerCutContract } from "../src/contract.js";
import { POWER_CUT_CONTRACT, PowerCutDisk } from "../src/index.js";
import { engine } from "./support.js";

/**
 * The power-cut contract with the transpiled engine doing the merging and rebuilding the base from its journal on
 * every reopen — the code a browser runs — over the shipped log on a disk that tears writes. The ordinary suite runs
 * the same contract on the stand-in engine; this is the run that shows the real one keeps the same promises.
 */
powerCutContract("the shipped stores, merging with the real engine", async () => new PowerCutDisk(), { engine: engine() });

describe("the power-cut sweep on the real engine", () => {
  it("journals a sync and folds it on the reopen, so the cut reopen has writes to be cut at", async () => {
    const sweeps = new Map<string, number>();
    for (const check of POWER_CUT_CONTRACT) {
      await check.run({ machine: async () => new PowerCutDisk(), engine: engine(), onSweep: (s) => sweeps.set(check.name, s.writes) });
    }
    // A reopen that wrote nothing would have nothing to cut; the contract refuses that itself, and this pins that
    // the real engine takes the journal path at all rather than falling back to whole-base saves.
    expect(sweeps.get("a reopen that is cut short reopens as the same workspace")).toBeGreaterThanOrEqual(2);
    expect(sweeps.get("a merging update is not started or it is finished")).toBe(4);
  });
});
