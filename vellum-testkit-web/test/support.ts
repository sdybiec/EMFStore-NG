import type { ContractSubject } from "../src/contract-checks.js";
import { project, type TestWorkspace } from "../src/index.js";

/**
 * Shared fixtures for the testkit's own suites. This is deliberately *not* a `.test.ts` file: importing one test file
 * from another re-runs its top-level `describe`s in the importer, which silently doubled the contract suite the first
 * time these fixtures lived in `conformance.test.ts`.
 */

/** The project every contract check is written against. */
export const CONTRACT_PROJECT = () => project({ book: { title: "orig", pages: "100" } });

/** Adapts a {@link TestWorkspace} to the contract's subject shape. */
export function asSubject(ws: TestWorkspace): ContractSubject {
  return {
    facade: ws.facade,
    commitAsAnotherClient: (operations) => ws.server.commitAs(ws.projectId, operations),
    serverState: () => ws.server.state(ws.projectId),
    reopen: async () => asSubject(await ws.reopen()),
  };
}
