/**
 * The History Browser view-model (milestone M7, drill-down {@code docs/design/vellum-rcp-history-browser.md}).
 * {@link com.humanfactor.emf.repository.clientkit.history.HistoryModel} lists a branch's versions as
 * {@link com.humanfactor.emf.repository.clientkit.history.HistoryRow}s (HEAD/BASE markers, a lane per branch) and compares any
 * two versions into a {@link com.humanfactor.emf.repository.clientkit.history.VersionDiff}, all through the
 * {@link com.humanfactor.emf.repository.clientkit.history.HistoryGateway} seam. {@link com.humanfactor.emf.repository.clientkit.history.HistoryEntry}
 * carries the {@code previous}/{@code mergedFrom}/{@code tags} topology the drill-down flags as the additive
 * server extension. SWT-free and headless-testable.
 */
package com.humanfactor.emf.repository.clientkit.history;
