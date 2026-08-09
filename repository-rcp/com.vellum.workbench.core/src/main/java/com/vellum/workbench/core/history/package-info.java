/**
 * The History Browser view-model (milestone M7, drill-down {@code docs/design/vellum-rcp-history-browser.md}).
 * {@link com.vellum.workbench.core.history.HistoryModel} lists a branch's versions as
 * {@link com.vellum.workbench.core.history.HistoryRow}s (HEAD/BASE markers, a lane per branch) and compares any
 * two versions into a {@link com.vellum.workbench.core.history.VersionDiff}, all through the
 * {@link com.vellum.workbench.core.history.HistoryGateway} seam. {@link com.vellum.workbench.core.history.HistoryEntry}
 * carries the {@code previous}/{@code mergedFrom}/{@code tags} topology the drill-down flags as the additive
 * server extension. SWT-free and headless-testable.
 */
package com.vellum.workbench.core.history;
