package com.vellum.workbench.ui.testers;

import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.vellum.workbench.ui.providers.StructuredEntry;
import org.eclipse.core.expressions.PropertyTester;

/**
 * Core-expression property tester for the {@link NodeKind} of a Model Explorer structure node, used to gate the
 * kind-specific structure actions (Delete Model vs. Delete Folder) so each is enabled only for the node kind it acts
 * on. The single property {@code nodeKind} is true when the selected element is a {@link StructuredEntry} whose
 * {@code node().kind()} matches the expected value ({@code MODEL} / {@code FOLDER} / {@code FILE}, case-insensitive).
 *
 * <p><b>Why it exists.</b> Delete Model and Delete Folder were both gated on {@code structureNodeSelected}, which
 * matches any structure node, so both were enabled for a model <em>and</em> for a folder; clicking the mismatched one
 * only popped a "Select a model/folder" info dialog. Testing the node kind lets each action disable itself for the
 * wrong kind, so a selected model offers only Delete Model and a selected folder only Delete Folder.
 *
 * <p>The kind is read straight off the node — no network — so enablement stays instant, and it re-reads live.
 * Registered on {@code java.lang.Object} (like the other testers here) so the {@code <test>} never throws a
 * {@code CoreException} on an unrelated selection — any non-{@code StructuredEntry} receiver is simply false.
 */
public final class NodeKindTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        if (!"nodeKind".equals(property) || !(receiver instanceof StructuredEntry entry) || expectedValue == null) {
            return false;
        }
        NodeKind kind = entry.node().kind();
        return kind != null && kind.name().equalsIgnoreCase(expectedValue.toString());
    }
}
