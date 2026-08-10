package com.humanfactor.emf.repository.clientkit.diag;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.transport.WireCodec;
import com.humanfactor.emf.repository.clientkit.sync.OperationCounts;
import com.humanfactor.emf.repository.clientkit.sync.OperationRenderer;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The Change-Package Inspector (drill-down {@code vellum-rcp-developer-perspective.md} §2): shows the operations
 * behind a commit/update at two levels — <em>semantic</em> (the shared {@link OperationRenderer}) and
 * <em>raw wire</em> (the JSON a commit actually sends, via {@link WireCodec#encodeChangePackage}). Read-only over
 * existing surfaces; no server change. SWT-free and headless-testable.
 */
public final class ChangePackageInspector {

    private final OperationRenderer renderer;

    public ChangePackageInspector() {
        this(OperationRenderer.basic());
    }

    public ChangePackageInspector(OperationRenderer renderer) {
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    /** Semantic labels for the operation roots (composite → summarized, primitive → typed). */
    public List<String> semantic(List<AbstractOperation> operations) {
        return operations.stream().map(renderer::label).toList();
    }

    /** The raw wire form — exactly what a commit encodes for this change package. */
    public Map<String, Object> rawWire(List<AbstractOperation> operations, LogMessage log) {
        return WireCodec.encodeChangePackage(new ChangePackage(operations, log));
    }

    public int compositeCount(List<AbstractOperation> operations) {
        return OperationCounts.composite(operations);
    }

    public int overallCount(List<AbstractOperation> operations) {
        return OperationCounts.overall(operations);
    }
}
