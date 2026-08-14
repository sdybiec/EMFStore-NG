package com.vellum.workbench.ui.changetree;

import com.humanfactor.emf.repository.model.ModelElementId;

/**
 * A synthetic child node in the change tree (drill-down {@code vellum-rcp-commit-update-dialogs.md} §2): the model
 * element an operation acts on, shown beneath the operation with the model-element icon (the mockup's bold
 * "Invoice 2013-456" / "Project Thunderstorm" leaves). Phase&nbsp;1 labels it by its {@link ModelElementId}; the
 * element-aware renderer (Phase&nbsp;2) resolves it to the element's display name.
 */
record AffectedElement(ModelElementId id) {
}
