package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.function.Consumer;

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
    private ProjectSpace projectSpace;
    private EContentAdapter adapter;
    private Consumer<AbstractOperation> sink; // null ⇒ append straight to the pending list
    private boolean suspended; // while true, translated operations are dropped, not recorded

    public NotificationChangeRecorder(XMIResource resource) {
        this.resource = resource;
        this.translator = new NotificationTranslator(new EmfElementIds(resource));
    }

    @Override
    public void install(ProjectSpace projectSpace) {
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
     * dropped instead of appended to the pending change set. Idempotent; safe to nest around a single
     * update because {@link #resume()} simply clears the flag.
     */
    public void suspend() {
        this.suspended = true;
    }

    /** Resumes recording after {@link #suspend()}. */
    public void resume() {
        this.suspended = false;
    }

    @Override
    public void beginComposite() {
        projectSpace.beginComposite();
    }

    @Override
    public void endComposite() {
        projectSpace.endComposite();
    }

    // ---- recording -------------------------------------------------------------

    private void record(AbstractOperation operation) {
        if (suspended) {
            return; // applying an incoming remote update — don't re-record it as a local edit
        }
        if (sink != null) {
            sink.accept(operation);
        } else {
            projectSpace.record(operation);
        }
    }
}
