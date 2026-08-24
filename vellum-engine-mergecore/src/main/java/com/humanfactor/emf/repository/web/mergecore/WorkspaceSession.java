package com.humanfactor.emf.repository.web.mergecore;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.Canonization;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.List;

import jsinterop.annotations.JsType;

/**
 * A stateful browser handle onto the transpiled offline-sync engine (ADR 0015 phase 2.7) — the broadened verb surface
 * over the one-shot {@link MergeCoreBundle#mergeJson}. It wraps the real {@link ProjectSpace} (the crash-recoverable
 * local workspace: base state + pending operation log + base version) and the real {@link Merger}, exposing the local
 * edit → reconcile loop the desktop and CLI run, now driven from JavaScript in the Web Worker.
 *
 * <p>The server transport stays in the host: the worker fetches the incoming operations (over `RepositoryEndpoint`),
 * hands them to {@link #applyIncoming}, and the synchronous engine reconciles them against the local pending edits —
 * the "async I/O hoisted around the synchronous engine" the runtime is built for. The reconcile is the <em>same</em>
 * 4-arg {@link Merger#merge(Project, List, List, com.humanfactor.emf.repository.merge.HeadlessMergePolicy)} the
 * merge-parity fixtures were generated with, so a session that records the fixture's local edits and applies its
 * incoming span reproduces the golden result exactly.
 */
@JsType(namespace = "vellum")
public final class WorkspaceSession {

  private final ProjectSpace projectSpace;
  private final Merger merger = new Merger();

  WorkspaceSession(ProjectSpace projectSpace) {
    this.projectSpace = projectSpace;
  }

  /**
   * Records local edits: decodes the WireCodec-JSON operation array, applies each to the workspace, and logs it to the
   * pending list — mirroring the desktop's "edit the model, then record the operation" flow (`ProjectSpace.record` logs
   * but does not apply, so applying is the caller's step). After this the workspace is at {@code base + local} and the
   * pending list is the local edits, exactly the state {@link #applyIncoming} reconciles.
   */
  public void recordAll(String opsJson) {
    List<AbstractOperation> ops = WireCodec.decodeOps(Json.parse(opsJson));
    for (AbstractOperation op : ops) {
      op.apply(projectSpace.project()); // advance the workspace, as an edit would
      projectSpace.record(op); // then log it to the pending / durable log
    }
  }

  /**
   * Reconciles a server-fetched incoming span against the local pending edits under the named policy (the update /
   * resolve step of the sync loop, spec §7.2 / §9), and returns the result in the merge-parity JSON shape
   * ({@code status, decisionCount, mergedProject, mergedPending}). On {@code MERGED} the session is rebased onto the new
   * head: pending is replaced with the merged operations (the workspace is already at the merged state, so they are
   * logged, not re-applied) and the base version advances. On {@code ABORTED} nothing is touched.
   *
   * @param incomingJson the incoming operations, in WireCodec JSON
   * @param policy       {@code PreferLocal} / {@code PreferIncoming} / {@code AbortOnHardConflict}
   * @param headVersion  the server head version the merge rebases onto (used only on {@code MERGED})
   */
  public String applyIncoming(String incomingJson, String policy, String headVersion) {
    Project workspace = projectSpace.project();
    List<AbstractOperation> local = projectSpace.pendingOperations();
    List<AbstractOperation> incoming = WireCodec.decodeOps(Json.parse(incomingJson));
    MergeResult result = merger.merge(workspace, local, incoming, MergeCoreBundle.policyFor(policy));
    String out = Json.write(Json.obj(
        "status", result.status().name(),
        "decisionCount", result.decisions().size(),
        "mergedProject", WireCodec.encodeProject(workspace),
        "mergedPending", WireCodec.encodeOps(result.mergedPending())));
    if (result.isMerged()) {
      projectSpace.clearPending();
      for (AbstractOperation op : result.mergedPending()) {
        projectSpace.record(op); // log only — the workspace already holds the merged state
      }
      projectSpace.setBaseVersion(VersionId.of(headVersion));
    }
    return out;
  }

  /** The current workspace project, in WireCodec JSON. */
  public String project() {
    return Json.write(WireCodec.encodeProject(projectSpace.project()));
  }

  /** The current pending (uncommitted local) operations, in WireCodec JSON. */
  public String pending() {
    return Json.write(WireCodec.encodeOps(projectSpace.pendingOperations()));
  }

  /**
   * The committed base-version state, in WireCodec JSON — the workspace with its pending edits unwound (newest-first),
   * on a copy so the live workspace is untouched. This is what the host persists as the {@code WorkspaceStore}
   * snapshot: reopening from it and replaying the pending log reproduces the current working state, matching the
   * engine's {@code ProjectSpace.recover(baseState, pendingLog)} contract.
   */
  public String baseProject() {
    Project base = projectSpace.project().copy();
    List<AbstractOperation> pending = projectSpace.pendingOperations();
    for (int i = pending.size() - 1; i >= 0; i--) {
      pending.get(i).reverse().apply(base);
    }
    return Json.write(WireCodec.encodeProject(base));
  }

  /**
   * The change package to send at commit, in the <em>exact</em> {@code WireCodec} envelope the server decodes
   * ({@code {operations, logMessage}}, spec §5.3/§7.1): the pending edits <b>canonized</b> for the wire (inverse-adjacent
   * pairs collapsed, sequential sets merged — as {@code SynchronizationController.commit} does) plus a {@link LogMessage}.
   * Built with the real {@link Canonization} and {@link WireCodec}, so it is byte-identical to the desktop/CLI commit
   * body — the parity the transpile exists to guarantee. The client timestamp is left {@code null} (the server records
   * the authoritative version time); the browser engine has no wall clock, and the emulated {@code Instant} does not
   * format ISO-8601.
   *
   * @param author  the commit author identity
   * @param message the commit log message
   */
  public String changePackageJson(String author, String message) {
    ChangePackage cp = new ChangePackage(
        Canonization.canonize(projectSpace.pendingOperations()), new LogMessage(author, null, message));
    return Json.write(WireCodec.encodeChangePackage(cp));
  }

  /**
   * Confirms a successful server commit (spec §7.1): drops the pending edits (now durable on the server) and advances
   * the base version to the committed one. After this the workspace and its base coincide.
   */
  public void markCommitted(String newVersion) {
    projectSpace.clearPending();
    projectSpace.setBaseVersion(VersionId.of(newVersion));
  }

  /** The base version the workspace is currently anchored at. */
  public String baseVersion() {
    return projectSpace.baseVersion().value();
  }

  /** Whether the workspace has uncommitted local edits. */
  public boolean hasPending() {
    return projectSpace.hasPendingOperations();
  }

  /** Discards uncommitted edits, restoring the workspace to its base version (spec §5.3). */
  public void revert() {
    projectSpace.revert();
  }
}
