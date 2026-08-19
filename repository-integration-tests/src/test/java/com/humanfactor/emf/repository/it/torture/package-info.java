/**
 * A Tier-A skeleton of the offline multi-user torture / stress harness
 * ({@code docs/design/offline-torture-test-harness.md}).
 *
 * <p>This is the smallest running slice that proves the design: one in-process
 * {@link com.humanfactor.emf.repository.server.RepositoryService} shared by N {@link ClientActor}s
 * (each a {@link com.humanfactor.emf.repository.client.ProjectSpace} +
 * {@link com.humanfactor.emf.repository.client.ApiChangeRecorder} +
 * {@link com.humanfactor.emf.repository.client.SynchronizationController}), a seeded
 * {@link LogicalScheduler} that interleaves edit/sync steps deterministically, and a
 * {@link ConvergenceOracle} that asserts every actor converges to a fresh checkout of the head after the
 * final drain. No networking, no threads, no wall-clocks — the whole run is a pure function of the
 * {@link ScenarioSpec}'s seed, so a failure reproduces from that seed.
 *
 * <p><b>Deliberately stubbed</b> (the design note's later layers): the literal offline seam
 * ({@code ConnectivityMonitor}/{@code SyncEngine}) is modelled here only as "defer the sync" (an actor that
 * skips its sync step stays divergent longer); the EMF driver, crash/restart via {@code enableDurability},
 * the richer operation-type generator, real-thread contention, and the serial-replay reference oracle are all
 * follow-on work. What this skeleton locks in is the spine: seed → schedule → actors over a shared server →
 * convergence oracle.
 */
package com.humanfactor.emf.repository.it.torture;
