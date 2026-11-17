package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * EMF-notification-driven {@link ChangeRecorder} (spec §5.2, §5.4). Instead of an
 * explicit editing API, it observes a live EMF model through an {@link EContentAdapter}
 * and translates each EMF {@link Notification} into the corresponding operation —
 * producing the <b>same</b> operations that {@code ApiChangeRecorder} produces by hand.
 *
 * <p>Command boundaries for composites can be opened/closed manually via
 * {@link #beginComposite()} / {@link #endComposite()}; {@link CommandStackChangeRecorder}
 * wires them automatically from an EMF command stack so each command becomes one composite.
 */
public final class NotificationChangeRecorder implements ChangeRecorder {

    private final XMIResource resource;
    private final NotificationTranslator translator;
    private Supplier<ProjectSpace> projectSpace;
    private EContentAdapter adapter;
    private Consumer<AbstractOperation> sink; // null ⇒ append straight to the pending list
    /** Nesting depth, not a flag: an inner resume must not un-suspend an outer apply. */
    private int suspendDepth;
    private long droppedWhileSuspended;
    private Consumer<AbstractOperation> droppedSink; // null ⇒ dropped operations are counted and not kept

    public NotificationChangeRecorder(XMIResource resource) {
        this.resource = resource;
        this.translator = new NotificationTranslator(new EmfElementIds(resource));
    }

    @Override
    public void install(Supplier<ProjectSpace> projectSpace) {
        this.projectSpace = projectSpace;
        this.adapter = new EContentAdapter() {
            @Override
            public void notifyChanged(Notification notification) {
                super.notifyChanged(notification); // keep the content adapter attached to new content
                if (!notification.isTouch()) {
                    translator.translate(notification, NotificationChangeRecorder.this::record);
                }
            }
        };
        resource.eAdapters().add(adapter);
    }

    @Override
    public void uninstall() {
        if (adapter != null) {
            resource.eAdapters().remove(adapter);
            adapter = null;
        }
    }

    /**
     * Redirects translated operations to a custom {@code sink} instead of the pending list.
     * Used by {@link CommandStackChangeRecorder} to buffer one command's operations before
     * grouping them; pass {@code null} to restore the default (append to the pending list).
     */
    void setSink(Consumer<AbstractOperation> sink) {
        this.sink = sink;
    }

    /**
     * Stops recording the operations this recorder translates until {@link #resume()}. This is how a
     * synchronizing client applies <em>incoming remote</em> changes to its live EMF model without
     * echoing them straight back as new local edits: the {@code SynchronizationController.update()}
     * mutates the model (firing EMF notifications), but while suspended those notifications are
     * dropped instead of appended to the pending change set.
     *
     * <p>Counted rather than flagged. It was a boolean, and the javadoc claimed that made it safe to nest —
     * which is exactly backwards: a boolean is safe to set <em>twice</em>, and a nested bracket's inner
     * {@code finally} would clear it while the outer apply was still running, silently re-enabling the echo
     * the bracket exists to prevent.
     */
    @Override
    public void suspend() {
        suspendDepth++;
    }

    /** Ends one {@link #suspend()}; recording resumes when the outermost is ended. Never goes below zero. */
    @Override
    public void resume() {
        if (suspendDepth > 0) {
            suspendDepth--;
        }
    }

    @Override
    public boolean isSuspended() {
        return suspendDepth > 0;
    }

    @Override
    public long droppedWhileSuspended() {
        return droppedWhileSuspended;
    }

    /**
     * Receives every operation dropped while suspended, for a caller that wants to look at them rather than
     * only count them; null clears it.
     *
     * <p>The sink runs inside the apply, so it must not mutate the model — that would be the very hazard this
     * exists to measure, committed by the instrument measuring it.
     */
    @Override
    public void onDropped(Consumer<AbstractOperation> sink) {
        this.droppedSink = sink;
    }

    @Override
    public void beginComposite() {
        projectSpace.get().beginComposite();
    }

    @Override
    public void endComposite() {
        projectSpace.get().endComposite();
    }

    // ---- recording -------------------------------------------------------------

    private void record(AbstractOperation operation) {
        if (isSuspended()) {
            // Applying an incoming remote update — don't re-record it as a local edit. Counted on the way out,
            // because "dropped" and "was never going to be recorded" are different facts and only one of them
            // used to be observable.
            droppedWhileSuspended++;
            if (droppedSink != null) {
                droppedSink.accept(operation);
            }
            return;
        }
        if (sink != null) {
            sink.accept(operation);
        } else {
            ProjectSpace space = projectSpace.get();
            if (appliesToTheSpace) {
                operation.apply(space.project());
            }
            space.record(operation);
        }
    }

    private boolean appliesToTheSpace;

    /**
     * Applies each recorded operation to the project space's project before recording it, for a recorder whose
     * model is a <b>copy</b> of that project rather than the project itself.
     *
     * <h2>Why recording alone is wrong for a copy</h2>
     * {@link ProjectSpace#record} appends to the pending list and, by its contract, expects the caller to have
     * applied the operation to the space's project already, so that the project stays "base plus pending". That
     * contract is what {@link EmfModelMapper#addEmptyModel} follows: apply, then record. A write-through
     * {@link EmfProject} satisfies it for free, because there the EMF model <em>is</em> the project, which is the
     * case this recorder was written for and the reason this is off by default: switched on over an
     * {@code EmfProject}, every edit would be applied twice.
     *
     * <p>The workbench's live editor is the other case. It materializes the space's project into an EMF resource
     * and edits that, so recording alone left the space's project at its old content while the pending list carried
     * the edit. A commit then advanced the space to the new version with the old content, and anything rebuilt from
     * it, a reopened editor or a reload after an update, showed the edit undone. Reported as a drag-and-drop reorder
     * of the Gutenberg Library's writers: committed correctly, checked out correctly elsewhere, and reverted in the
     * author's own editor.
     *
     * @return this recorder, for chaining at construction
     */
    public NotificationChangeRecorder appliesToTheSpace() {
        this.appliesToTheSpace = true;
        return this;
    }
}
