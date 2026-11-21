package com.vellum.emf.ui;

import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder.UndoOutcome;
import com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack;

import java.util.Optional;

import org.eclipse.emf.edit.ui.action.UndoAction;

/**
 * EMF's Undo action, saying which of three things it is about to do.
 *
 * <h2>The substitution this ends</h2>
 * An undo on a Vellum model has three outcomes and the label covered all of them. It removes the command's entry
 * from the pending log — a true undo; or, if that entry was already committed, records the inverses as a
 * <b>new forward edit</b>, which is sound but is a fresh change to commit rather than the removal of one; or, if a
 * non-command edit landed on top of it, does that <em>and discards every remaining undo</em>, because the stack
 * has stopped describing the log and the next pop could not land.
 *
 * <p>EMF's own {@code UndoAction} is enabled from {@code CommandStack.canUndo()}, which knows the stack and nothing
 * about the pending log, so all three arrived under "Undo Set Title" and the user learned which one had happened
 * from the effects. The third is the expensive one: losing the whole undo history is not a thing to discover.
 *
 * <h2>Why the label can be right now</h2>
 * {@link com.humanfactor.emf.repository.clientkit.emf.VellumCommandStack} announces an undo's start before
 * {@code super.undo()} runs, so {@code CommandStackChangeRecorder.undoOutcome()} can read the same facts the undo
 * will act on, before anything moves. The stack being mandatory is what makes that dependable rather than
 * best-effort — an editor on a plain {@code BasicCommandStack} could not answer at all, and is refused the model.
 *
 * <h2>What it deliberately does not do</h2>
 * It never disables the action and never changes what the undo does. Compensating is correct, and a user entitled
 * to undo a committed edit should be able to; the defect was silence, not behaviour. So the qualifier is additive:
 * the standard label first, then a short suffix, with the explanation in the tooltip where there is room for it.
 *
 * <p>Redo needs no equivalent. A redo always re-executes the command and records what it fires fresh — there is no
 * pop-or-compensate fork to disclose.
 *
 * <h2>How an editor adopts it, and why it lives here</h2>
 * Override {@code createUndoAction()} on your {@code EditingDomainActionBarContributor} to return one of these.
 * That is EMF's own hook, and it reaches the workbench's global Edit &gt; Undo, its keybinding and any toolbar
 * item in one move, because the contributor retargets {@code ActionFactory.UNDO} to whatever it returns. Both of
 * this repository's editors do exactly that and nothing else: {@code ReflectiveModelEditorActionBarContributor}
 * in the workbench, and the generated {@code EXTLibraryActionBarContributor}, which the Vellum editor templates
 * generate that way ({@code repository-rcp/emf-codegen}).
 *
 * <p>It sits in {@code com.vellum.emf.ui} rather than in the workbench because of what a consumer would
 * otherwise have to take with it. This began in {@code com.vellum.workbench.emf}, whose only exported package is
 * {@code x-friends}'d to the test bundle and which requires {@code org.eclipse.ui} and the Vellum workbench UI —
 * so a third-party editor could not reach the class at all, and the sample editor could only reach it through a
 * friendship nobody outside this repository can grant themselves. A sample that demonstrates something a reader
 * cannot copy is worse than no sample. This bundle requires neither the workbench nor the Eclipse UI: an
 * {@code UndoAction} and the recorder, which is all the action actually uses.
 */
public class VellumUndoAction extends UndoAction {

    /** Appended when the undo will record a reversing edit rather than remove the entry it is undoing. */
    static final String AS_NEW_EDIT = " (as a new edit)";

    /** Appended when it will also discard the undo history, which is the outcome worth warning about. */
    static final String AS_NEW_EDIT_CLEARING_HISTORY = " (as a new edit — clears undo history)";

    @Override
    public void update() {
        super.update(); // enablement and the standard "Undo <command>" label, unchanged
        if (!isEnabled()) {
            return; // nothing to qualify, and no outcome worth reading
        }
        outcome().ifPresent(outcome -> {
            switch (outcome) {
                case COMPENSATE -> {
                    qualify(AS_NEW_EDIT);
                    setToolTipText("This edit has already been committed, so it cannot be removed from the "
                            + "pending changes. Undoing it records a new change that reverses it, which you can "
                            + "commit like any other.");
                }
                case COMPENSATE_AND_DISCARD_HISTORY -> {
                    qualify(AS_NEW_EDIT_CLEARING_HISTORY);
                    setToolTipText("A change made outside the editor's commands was recorded after this one, so "
                            + "it can no longer be removed from the pending changes. Undoing it records a new "
                            + "change that reverses it, and clears the undo history — later undos would not be "
                            + "able to find their changes either.");
                }
                default -> {
                    // POP is the ordinary undo and NONE cannot reach here (the action would be disabled), so the
                    // standard label is exactly right and adding to it would be noise on the common path.
                }
            }
        });
    }

    /**
     * Adds {@code suffix} to the label <em>before</em> the accelerator, which is not the same as appending it.
     *
     * <h2>Why not simply concatenate</h2>
     * EMF's label is {@code "&Undo Set@Ctrl+Z"}: JFace keeps the accelerator inside the text, after a tab or an
     * {@code @}, and {@code ActionContributionItem} runs {@code LegacyActionTools.removeAcceleratorText} —
     * everything from the last such separator onwards — before putting the text on the menu item. Appended at the
     * end, the qualifier lands <b>after</b> that separator and is cut off by exactly that call, so the menu shows
     * "Undo Set" and the warning never reaches the user. It is also then inside what {@code Action.setText} tries
     * to parse as an accelerator.
     *
     * <p>Measured, not reasoned about: a falsification of this class printed the raw label as
     * {@code &Undo Set@Ctrl+Z}, and a test reading {@code getText()} would have called the appended version
     * correct. The test therefore asserts on the label with the accelerator removed — what the menu item is
     * actually given.
     */
    private void qualify(String suffix) {
        String text = getText();
        int accelerator = text.lastIndexOf('\t'); // JFace's own order: tab first, '@' only if there is no tab
        if (accelerator < 0) {
            accelerator = text.lastIndexOf('@');
        }
        setText(accelerator < 0 ? text + suffix
                : text.substring(0, accelerator) + suffix + text.substring(accelerator));
    }

    /**
     * The outcome, asked of the recorder listening to this domain's command stack, or empty when none is.
     *
     * <h2>Why the stack and not the resource</h2>
     * This looked for a {@code VellumLiveResource} in the domain's resource set first, and that answered for one
     * editor only. The generated editor loads a {@code VellumLiveResource}; {@code ReflectiveModelEditor} builds
     * its resource through {@code EmfModelMapper} and has none — so the qualifier would simply never appear in
     * the editor whose action bar this is wired into, and nothing would have said so. The command stack is what
     * both editors have, what both are <em>required</em> to have, and what the recorder actually attached itself
     * to.
     *
     * <p>Empty is the honest answer where nothing is recording — a domain that is not editing a Vellum model, or
     * one whose recorder has not been installed yet. It is <em>not</em> {@code NONE}, which would mean "nothing to
     * undo": a label qualified on an absent answer would be a confident statement about a fork that may not exist.
     */
    private Optional<UndoOutcome> outcome() {
        if (getEditingDomain() == null
                || !(getEditingDomain().getCommandStack() instanceof VellumCommandStack stack)) {
            return Optional.empty();
        }
        return CommandStackChangeRecorder.installedOn(stack).map(CommandStackChangeRecorder::undoOutcome);
    }
}
