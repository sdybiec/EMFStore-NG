package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;

import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.command.CommandStackListener;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayList;
import java.util.EventObject;
import java.util.List;

/**
 * Automatic composite grouping driven by the EMF command stack (spec §5.2, §5.4).
 *
 * <p>Wraps a {@link NotificationChangeRecorder} and registers as a {@link CommandStackListener}
 * on an EMF {@link CommandStack}. The operations translated from the notifications a command
 * fires while it executes are buffered; when the command stack signals a boundary —
 * {@link #commandStackChanged}, raised after each execute/undo/redo — the buffered operations
 * are flushed to the project space as a single {@link CompositeOperation}. One user command
 * therefore becomes one atomic operation for conflict detection and merging, with no manual
 * {@code beginComposite}/{@code endComposite} bookkeeping. A command that produced exactly one
 * operation is recorded as-is, so trivial edits are not wrapped in a singleton composite.
 *
 * <p>This is the notification recorder's intended production wiring: editors that mutate the
 * model through {@code EditingDomain} commands get correctly-scoped composites for free. Edits
 * made outside a command (direct {@code eSet}) are still recorded, and flush at the next
 * command boundary or on {@link #uninstall()}.
 */
public final class CommandStackChangeRecorder implements ChangeRecorder, CommandStackListener {

    private final NotificationChangeRecorder inner;
    private final CommandStack commandStack;
    private final List<AbstractOperation> commandBuffer = new ArrayList<>();
    private ProjectSpace projectSpace;

    public CommandStackChangeRecorder(XMIResource resource, CommandStack commandStack) {
        this.inner = new NotificationChangeRecorder(resource);
        this.commandStack = commandStack;
    }

    @Override
    public void install(ProjectSpace projectSpace) {
        this.projectSpace = projectSpace;
        inner.install(projectSpace);
        inner.setSink(commandBuffer::add); // buffer per command instead of appending directly
        commandStack.addCommandStackListener(this);
    }

    /**
     * Delegates to the wrapped notification recorder, which is what makes this recorder bracketable at all.
     *
     * <p>It was not, and the gap was invisible: this class calls itself "the notification recorder's intended
     * production wiring", exposed no suspend, and held its inner recorder privately — so
     * {@code RecorderManagedController}, whose whole purpose is to bracket the apply, could not accept the
     * recorder an EMF editor would actually deploy.
     */
    @Override
    public void suspend() {
        inner.suspend();
    }

    @Override
    public void resume() {
        inner.resume();
    }

    @Override
    public boolean isSuspended() {
        return inner.isSuspended();
    }

    @Override
    public long droppedWhileSuspended() {
        return inner.droppedWhileSuspended();
    }

    @Override
    public void onDropped(java.util.function.Consumer<AbstractOperation> sink) {
        inner.onDropped(sink);
    }

    @Override
    public void uninstall() {
        commandStack.removeCommandStackListener(this);
        flush(); // emit any trailing non-command edits
        inner.setSink(null);
        inner.uninstall();
    }

    /** A command completed (execute/undo/redo): group its operations into one composite. */
    @Override
    public void commandStackChanged(EventObject event) {
        flush();
    }

    private void flush() {
        if (commandBuffer.isEmpty()) {
            return;
        }
        AbstractOperation grouped = commandBuffer.size() == 1
                ? commandBuffer.get(0)
                : new CompositeOperation(List.copyOf(commandBuffer));
        commandBuffer.clear();
        projectSpace.record(grouped);
    }

    @Override
    public void beginComposite() {
        projectSpace.beginComposite();
    }

    @Override
    public void endComposite() {
        projectSpace.endComposite();
    }
}
