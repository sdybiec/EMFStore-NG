package com.humanfactor.emf.repository.clientkit.emf;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.Command;

/**
 * A command stack that announces one boundary per <b>user</b> command, not one per {@code execute}.
 *
 * <h2>Why a listener cannot do this on its own</h2>
 * {@link CommandStackChangeRecorder} groups by listening: it buffers the operations a command produces and flushes
 * them at each {@code commandStackChanged}. That is enough until a command executes another command <em>through the
 * stack</em>, because {@code BasicCommandStack.execute} notifies listeners at the end of every call, including the
 * nested ones — and it does so while the outer command is still running.
 *
 * <p>The result is not merely a lost grouping, it is a wrong one. Measured against a plain {@code BasicCommandStack},
 * one user command that sets an attribute, runs a nested command, then sets another attribute produces <b>two</b>
 * entries:
 *
 * <pre>
 *   Composite[title := outer-before, subtitle := inner]   &lt;- the outer's first edit, filed under the inner command
 *   AttributeOperation title := outer-after               &lt;- the outer's last edit, on its own
 * </pre>
 *
 * The boundary falls in the middle of the user's action, so the first entry claims the inner command did something
 * it did not, and an undo of that action pops only the tail of it.
 *
 * <p>No listener can tell that apart. At the nested notification the stack looks exactly as it does after two
 * ordinary sequential commands — same {@code getMostRecentCommand}, same list, same top. The signal that is missing
 * is "we are still inside an outer execute", and only the stack knows it. This is the same conclusion EMFStore
 * reached: its {@code EMFStoreBasicCommandStack} keeps a {@code currentCommand} field and notifies only for the
 * outermost execute.
 *
 * <h2>What it costs</h2>
 * Suppression applies to {@code execute} only. {@code undo} and {@code redo} are never nested by EMF and notify as
 * before, so the recorder's undo handling is untouched.
 *
 * <p>The stack has to be <em>constructed</em>, which is the real constraint: an editor gets this only where it
 * builds its own editing domain, as {@code ReflectiveModelEditor} does. The recorder still installs on any
 * {@link org.eclipse.emf.common.command.CommandStack} and behaves as it always did — a third-party editor keeps
 * working, and keeps the nesting flaw. Requiring this stack everywhere would buy correctness the recorder cannot
 * enforce anyway, so it is offered rather than demanded.
 */
public class NestingAwareCommandStack extends BasicCommandStack {

    /** How many {@code execute} calls are on the JVM stack right now; 1 is the outermost. */
    private int depth;

    @Override
    public void execute(Command command) {
        depth++;
        try {
            super.execute(command);
        } finally {
            depth--;
        }
    }

    /**
     * Notifies only when the outermost {@code execute} finishes — or when something other than execute asks.
     *
     * <p>{@code super.execute} notifies at the end of its own call, so the depth seen here is the depth of the call
     * doing the notifying: 1 for the outermost execute, more for a nested one. {@code undo}, {@code redo} and
     * {@code flush} notify at depth 0 and are deliberately let through, which is why undo behaviour is unchanged.
     */
    @Override
    protected void notifyListeners() {
        if (depth <= 1) {
            super.notifyListeners();
        }
    }
}
