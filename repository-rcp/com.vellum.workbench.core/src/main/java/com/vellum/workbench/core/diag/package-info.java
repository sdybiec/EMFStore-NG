/**
 * Developer-perspective diagnostics for the workbench (milestone M10, drill-down
 * {@code docs/design/vellum-rcp-developer-perspective.md}). {@link com.vellum.workbench.core.diag.DiagnosticsRecorder}
 * is the Sync Trace — an app-level wrapper that times each SDK operation and records the propagated
 * {@code traceId} to a bounded ring buffer (NDJSON export); {@link com.vellum.workbench.core.diag.ChangePackageInspector}
 * renders pending/version operations semantically and as raw wire ({@code WireCodec}). Read-only over existing
 * surfaces — no server or SDK change — SWT-free and headless-testable.
 */
package com.vellum.workbench.core.diag;
