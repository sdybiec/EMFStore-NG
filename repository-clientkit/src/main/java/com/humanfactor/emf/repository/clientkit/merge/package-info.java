/**
 * The Merge Wizard view-model (milestone M6, drill-down {@code docs/design/vellum-rcp-merge-wizard.md}).
 * {@link com.humanfactor.emf.repository.clientkit.merge.MergeSession} turns a {@code ConflictInbox}'s decisions into
 * {@link com.humanfactor.emf.repository.clientkit.merge.MergeRow}s, lets the user resolve each conflict independently, and
 * produces the {@code InteractiveMergePolicy.MergeChoicePrompt} the SDK {@code Merger} consumes — so the wizard
 * drives the real merge machinery. SWT-free and headless-testable; it is the CONFLICT hand-off target of the M5
 * update flow.
 */
package com.humanfactor.emf.repository.clientkit.merge;
