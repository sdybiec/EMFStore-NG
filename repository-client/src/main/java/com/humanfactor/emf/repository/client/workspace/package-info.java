/**
 * <b>The documented entry point to the Vellum Workspace SDK — the front door.</b> A newcomer starts and, in the 80%
 * case, stays here; the low-level kit sits below as the SPI / power layer (golden-paths design note §Option&nbsp;6).
 *
 * <h2>The 80% API</h2>
 * <ul>
 *   <li>{@link com.humanfactor.emf.repository.client.workspace.WorkspaceSdk} — open a workspace, add servers, log in,
 *       share / checkout / list projects.</li>
 *   <li>{@link com.humanfactor.emf.repository.client.workspace.WorkspaceProject} — a task-shaped handle over one
 *       project: {@code edit} · {@code push} · {@code update} · {@code sync} · {@code resolve} · {@code conflicts}.
 *       The verbs live on the object they act on, so autocomplete teaches the API.</li>
 *   <li>Outcomes: {@link com.humanfactor.emf.repository.client.SyncResults} (typed results) with the throwing fast
 *       path {@code orThrow()}, and {@link com.humanfactor.emf.repository.client.SyncOutcomeException}. Merge policy is
 *       always explicit, defaulting only to the safe {@code AbortOnHardConflictPolicy}.</li>
 * </ul>
 *
 * <h2>One binding down, one flavor over</h2>
 * <ul>
 *   <li>EMF: {@code EmfWorkspace.of(conn).checkout(...)} returns an {@code EmfWorkspaceProject} whose {@code edit(...)}
 *       is ordinary EMF with the recorder lifecycle managed for you (in {@code repository-clientkit-emf}).</li>
 *   <li>Trying / testing: {@code LocalServer.inMemory().withUser(...).start()} stands up a secured loopback server in
 *       one line (in {@code repository-cli}).</li>
 *   <li>Recipes: {@code docs/design/vellum-sdk-cookbook.md} — one compiled, tested snippet per common scenario.</li>
 * </ul>
 *
 * <h2>The SPI / power layer (below this door)</h2>
 * The parent package {@link com.humanfactor.emf.repository.client} holds the seams the façade sits above —
 * {@link com.humanfactor.emf.repository.client.ProjectSpace},
 * {@link com.humanfactor.emf.repository.client.SynchronizationController}, the change recorders — and the kit adds the
 * gateways and transports. They stay public and are what the RCP workbench, {@code repository-clientkit}, and the
 * conformance TCK build on; a newcomer does not need them. See the golden-paths note for the full layering.
 *
 * <p>Design: docs/design/vellum-sdk.md, docs/design/vellum-sdk-golden-paths.md. All types additive over the Core SDK.
 */
package com.humanfactor.emf.repository.client.workspace;
