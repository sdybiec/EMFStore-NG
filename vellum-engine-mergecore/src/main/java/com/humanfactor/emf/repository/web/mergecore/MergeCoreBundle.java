package com.humanfactor.emf.repository.web.mergecore;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.merge.MergeResult;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.merge.PreferIncomingPolicy;
import com.humanfactor.emf.repository.merge.PreferLocalPolicy;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;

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

  /** An empty conflict result grades to NONE — proves ConflictResult transpiled and runs. */
  public static String emptyResultSeverity() {
    return new ConflictResult(new ArrayList<>()).maxSeverity().name();
  }

  /** A fresh model-element id — proves ModelElementId (UUID) transpiled and runs in the browser. */
  public static String freshId() {
    return ModelElementId.create().toString();
  }

  /** The merge engine's class name — forces the full Merger closure into the bundle. */
  public static String engine() {
    return Merger.class.getName();
  }

  /** The sync engine's class names — forces the ProjectSpace + SynchronizationController closure into the bundle. */
  public static String syncEngine() {
    return ProjectSpace.class.getName() + "," + SynchronizationController.class.getName();
  }

  /**
   * The <b>parity-gate</b> entry (ADR 0015 phase 2.8): replays one golden merge fixture through the transpiled
   * {@link Merger} and returns the result as a JSON string. It mirrors the Java generator
   * ({@code MergeParityFixtures.buildFixture}) step for step — decode the base project + local + incoming ops from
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

  private static HeadlessMergePolicy policyFor(String name) {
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
