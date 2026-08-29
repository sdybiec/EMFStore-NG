package com.humanfactor.emf.repository.web.mergecore;

import com.humanfactor.emf.repository.conflict.FineGrainedConflictStrategy;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.version.VersionId;

import java.util.ArrayList;
import java.util.List;

import jsinterop.annotations.JsType;

/**
 * The JavaScript entrypoint of the transpiled merge core (ADR 0015 phase 2.6). It exists so the KIE J2CL `build`
 * goal has a `@JsType` surface to compile the real merge closure from; the copied `repository-core` merge/conflict/
 * operation/model/change/version/transport classes are transpiled alongside it into the bundle.
 *
 * <p>The methods touch the real, server-validated types so the engine's core is genuinely exercised across the
 * JsInterop boundary — the same code the desktop and CLI run, now in JavaScript.
 */
@JsType(namespace = "vellum")
public final class MergeCoreBundle {

  private MergeCoreBundle() {
  }

  /** The stronger of two conflict severities — a pure merge-core primitive, callable from JS. */
  public static String maxSeverity(String a, String b) {
    Severity max = Severity.max(Severity.valueOf(a), Severity.valueOf(b));
    return max.name();
  }

  /**
   * The <b>parity-gate</b> entry (ADR 0015 phase 2.8): replays one golden merge fixture through the transpiled
   * {@link Merger} and returns the result as a JSON string. It mirrors the Java generator
   * ({@code MergeParityFixturesTest.buildFixture}) step for step — decode the base project + local + incoming ops from
   * their {@code WireCodec} JSON, apply the local ops so the workspace is at base+local, run the merge under the named
   * policy, and encode {@code {status, decisionCount, mergedProject, mergedPending}}. Because this is the *same* merge
   * and {@code WireCodec} the goldens were generated with, the JS runner's field-by-field comparison must match exactly.
   *
   * @param baseJson     the base project, in WireCodec JSON (a JSON string)
   * @param localJson    the local operations, in WireCodec JSON
   * @param incomingJson the incoming operations, in WireCodec JSON
   * @param policy       {@code PreferLocal} / {@code PreferIncoming} / {@code AbortOnHardConflict}
   * @return the merged result as a JSON string, in the fixtures' {@code expected} shape
   */
  public static String mergeJson(String baseJson, String localJson, String incomingJson, String policy) {
    Project workspace = WireCodec.decodeProject(Json.parse(baseJson));
    List<AbstractOperation> local = WireCodec.decodeOps(Json.parse(localJson));
    List<AbstractOperation> incoming = WireCodec.decodeOps(Json.parse(incomingJson));
    for (AbstractOperation op : local) {
      op.apply(workspace); // the merger expects the workspace already at base + local
    }
    MergeResult result = new Merger().merge(workspace, local, incoming, policyFor(policy));
    return Json.write(Json.obj(
        "status", result.status().name(),
        "decisionCount", result.decisions().size(),
        "mergedProject", WireCodec.encodeProject(workspace),
        "mergedPending", WireCodec.encodeOps(result.mergedPending())));
  }

  /**
   * Opens a stateful {@link WorkspaceSession} over the transpiled offline-sync engine (ADR 0015 phase 2.7) — the
   * broadened verb surface beyond the one-shot {@link #mergeJson}. The worker holds the returned session and drives the
   * local edit → reconcile loop through its methods (`recordAll` / `applyIncoming` / `project` / `pending` / …), with
   * the server transport supplied by the host around it.
   *
   * @param baseJson    the committed base project, in WireCodec JSON
   * @param projectId   the project identifier the workspace is opened for
   * @param baseVersion the base version id the workspace starts at (non-empty)
   */
  public static WorkspaceSession openSession(String baseJson, String projectId, String baseVersion) {
    Project base = WireCodec.decodeProject(Json.parse(baseJson));
    return new WorkspaceSession(new ProjectSpace(projectId, base, VersionId.of(baseVersion)));
  }

  /**
   * Applies a sequence of operations to a base project and returns the result (ADR 0015 phase 2.9 — the torture
   * harness's oracle surface). It decodes the base project and the {@code WireCodec}-JSON op list, applies each op in
   * order through the real transpiled {@link AbstractOperation#apply}, and re-encodes the mutated project. Used by the
   * Tier-WA oracle to materialize a head from genesis+ops and to check the reverse-cancellation law without threading a
   * whole {@link WorkspaceSession}.
   *
   * @param baseJson the base project, in WireCodec JSON
   * @param opsJson  the operations to apply, in WireCodec JSON
   * @return the mutated project, in WireCodec JSON
   */
  public static String applyOps(String baseJson, String opsJson) {
    Project workspace = WireCodec.decodeProject(Json.parse(baseJson));
    for (AbstractOperation op : WireCodec.decodeOps(Json.parse(opsJson))) {
      op.apply(workspace);
    }
    return Json.write(WireCodec.encodeProject(workspace));
  }

  /**
   * Reverses a sequence of operations — each op replaced by its {@link AbstractOperation#reverse inverse}, in the same
   * list order (the caller applies them back-to-front). Exposes the merge core's operation-inversion algebra to JS so
   * the Tier-WA oracle can assert reverse-cancellation ({@code apply(head, reverse(ops)) == base}) and the involution
   * axiom ({@code reverse(reverse(ops)) == ops}) against the same code the server runs.
   *
   * @param opsJson the operations to invert, in WireCodec JSON
   * @return the inverted operations, in WireCodec JSON, in input order
   */
  public static String reverseOps(String opsJson) {
    List<AbstractOperation> ops = WireCodec.decodeOps(Json.parse(opsJson));
    List<AbstractOperation> reversed = new ArrayList<>();
    for (AbstractOperation op : ops) {
      reversed.add(op.reverse());
    }
    return Json.write(WireCodec.encodeOps(reversed));
  }

  /**
   * The fine-grained conflict severity of two operations, by name — the merge core's real
   * {@link FineGrainedConflictStrategy#conflicts detector}, callable from JS. The Tier-WA oracle uses it to assert
   * detector self-agreement (symmetry: {@code conflictSeverity(a, b) == conflictSeverity(b, a)}) over committed op pairs.
   *
   * @param aJson one operation, in WireCodec JSON
   * @param bJson the other operation, in WireCodec JSON
   * @return the conflict {@link Severity} name
   */
  public static String conflictSeverity(String aJson, String bJson) {
    AbstractOperation a = WireCodec.decodeOp(Json.parse(aJson));
    AbstractOperation b = WireCodec.decodeOp(Json.parse(bJson));
    return new FineGrainedConflictStrategy().conflicts(a, b).name();
  }

  /** Resolves a headless merge policy by name; shared with {@link WorkspaceSession}. */
  static HeadlessMergePolicy policyFor(String name) {
    switch (name) {
      case "PreferLocal":
        return new PreferLocalPolicy();
      case "PreferIncoming":
        return new PreferIncomingPolicy();
      case "AbortOnHardConflict":
        return new AbortOnHardConflictPolicy();
      default:
        throw new IllegalArgumentException("unknown policy " + name);
    }
  }
}
