package com.humanfactor.emf.repository.web.mergecore;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.conflict.ConflictResult;
import com.humanfactor.emf.repository.conflict.Severity;
import com.humanfactor.emf.repository.merge.Merger;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.ArrayList;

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
}
