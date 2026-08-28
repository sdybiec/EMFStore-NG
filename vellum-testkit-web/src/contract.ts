import { describe, it } from "vitest";
import { WORKSPACE_CONTRACT, type ContractSubject } from "./contract-checks.js";

/**
 * Runs the workspace conformance contract as a vitest suite.
 *
 * This is a separate entry point (`@vellum/testkit/contract`) because it imports vitest, and the rest of the testkit
 * must stay usable from a runner that is not vitest. The checks themselves live in `contract-checks.ts` as plain
 * functions; this only names them and wires each to a fresh subject.
 *
 * ```ts
 * import { workspaceContract } from "@vellum/testkit/contract";
 * import { openTestWorkspace, project } from "@vellum/testkit";
 *
 * workspaceContract("openTestWorkspace", async () => {
 *   const ws = await openTestWorkspace({ initial: project({ book: { title: "orig", pages: "100" } }) });
 *   return {
 *     facade: ws.facade,
 *     commitAsAnotherClient: (ops) => ws.server.commitAs(ws.projectId, ops),
 *     serverState: () => ws.server.state(ws.projectId),
 *     reopen: async () => …,
 *   };
 * });
 * ```
 *
 * A check that needs {@link ContractSubject.reopen} against a subject that has none is **failed**, not skipped — a
 * silent skip would let an implementation claim conformance for recovery behaviour it never implemented.
 */
export function workspaceContract(name: string, open: () => Promise<ContractSubject>): void {
  describe(`workspace contract: ${name}`, () => {
    for (const check of WORKSPACE_CONTRACT) {
      it(check.name, async () => {
        const subject = await open();
        if (check.needsReopen && !subject.reopen) {
          throw new Error(
            `${name} does not implement reopen(), so it cannot claim the recovery part of the contract; ` +
              "provide reopen() or state plainly that this implementation is not conformant",
          );
        }
        await check.run(subject);
      });
    }
  });
}

export { WORKSPACE_CONTRACT, assertEqual, assertTrue, assertThrows } from "./contract-checks.js";
export type { ContractSubject, ContractCheck } from "./contract-checks.js";
