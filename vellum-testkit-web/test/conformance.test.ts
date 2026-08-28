import { workspaceContract } from "../src/contract.js";
import { openTestWorkspace } from "../src/index.js";
import { asSubject, CONTRACT_PROJECT } from "./support.js";

/**
 * The testkit's own workspace, run against the contract it publishes. This is the check that keeps the two honest:
 * the contract is what `@vellum/testkit` tells app authors the workspace does, and this is the only thing standing
 * between that promise and the code.
 */
workspaceContract("openTestWorkspace", async () => asSubject(await openTestWorkspace({ initial: CONTRACT_PROJECT() })));
