package com.vellum.workbench.emf;

import org.eclipse.emf.common.command.CommandStack;

/**
 * Raised when an editor's command stack cannot record a Vellum model correctly, so the model is not opened in it.
 * {@code ModelEditorOpener.openIn} then closes that editor and opens the model in the reflective editor, which can.
 *
 * <h2>Why this is refused rather than degraded</h2>
 * A recorder can listen to any {@code CommandStack}, and listening is not enough. A plain
 * {@code BasicCommandStack} notifies at the end of every {@code execute} including nested ones, never says a command
 * is about to begin, and reports a failed command with the same after-state as a flushed stack. Each of those
 * produces a change package that is wrong rather than merely coarse: a command's edits filed under a command that
 * did not make them, a stray edit labelled with a command that never touched it, and an undo the user is entitled to
 * silently withdrawn.
 *
 * <p>That package is the durable artifact a commit sends and a composite is the atomic unit merge reasons about, so
 * a wrong one is wrong offline, wrong on the wire, and wrong in the history. Nothing at runtime can distinguish an
 * editor that happens to stay within the flat case from one that is mis-grouping right now — the degradation is
 * undetectable, and an undetectable one cannot be offered as a lesser tier.
 *
 * <p>The remedy is small and belongs to the editor's author: build the editing domain on a
 * {@link com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack}. Where the domain is constructed
 * that is one argument ({@code ReflectiveModelEditor}). In a generated EMF editor it is what the Vellum editor
 * templates generate when the genmodel switches them on, as the Extended Library sample shows; without them it is an
 * {@code @generated NOT} on {@code initializeEditingDomain}, which JMerge preserves across regeneration.
 * The message points at the guide ({@code docs/vellum-generated-editor-guide.md}) rather than describing the edit,
 * because whoever hits this is the person who can act on it, and the guide covers what else the editor needs.
 */
public class UnsupportedCommandStackException extends IllegalStateException {

    private static final long serialVersionUID = 1L;

    public UnsupportedCommandStackException(String editorId, CommandStack stack) {
        super("This editor cannot edit a Vellum model: its command stack is "
                + (stack == null ? "absent" : stack.getClass().getName())
                + ", which cannot say when a command begins, cannot suppress a nested command's boundary, and "
                + "reports a failed command exactly as it reports a flushed stack. Recording through it would "
                + "produce a change package that is wrong rather than coarse, and nothing can detect when. "
                + "Build the editing domain on com.humanfactor.emf.repository.clientkit.emf."
                + "VellumCommandStack instead. For a generated EMF editor, regenerate it with the Vellum editor "
                + "templates, which do that and the rest of what Vellum needs from the editor: see "
                + "docs/vellum-generated-editor-guide.md. [editor: " + editorId + "]");
    }
}
