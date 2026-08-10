/**
 * Editor selection for opening models (milestone M2, drill-down {@code docs/design/vellum-rcp-emf-onboarding.md}
 * §5). {@link com.humanfactor.emf.repository.clientkit.editor.ModelEditorSelector} picks the EMF editor registered for a model's
 * content type through the {@link com.humanfactor.emf.repository.clientkit.editor.EditorRegistry} seam, and falls back to the
 * reflective editor when none is registered. SWT-free and headless-testable; the production
 * {@code EditorRegistry} wraps Eclipse's {@code IEditorRegistry} content-type editor associations.
 */
package com.humanfactor.emf.repository.clientkit.editor;
