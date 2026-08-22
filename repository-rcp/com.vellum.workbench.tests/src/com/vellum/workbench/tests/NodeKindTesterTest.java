package com.vellum.workbench.tests;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.vellum.workbench.ui.providers.StructuredEntry;
import com.vellum.workbench.ui.testers.NodeKindTester;
import org.junit.Test;

/**
 * Unit coverage for {@link NodeKindTester} — the property tester that gates Delete Model vs. Delete Folder by node
 * kind so each action is enabled only for the kind it acts on (a selected model offers only Delete Model; a selected
 * folder only Delete Folder). Pure logic over a constructed {@link StructuredEntry}; no workbench or SWT.
 */
public final class NodeKindTesterTest {

    private final NodeKindTester tester = new NodeKindTester();

    @Test
    public void modelNodeMatchesModelButNotFolder() {
        StructuredEntry model = entry(NodeKind.MODEL);
        assertTrue("Delete Model enabled on a model", tester.test(model, "nodeKind", NO_ARGS, "MODEL"));
        assertFalse("Delete Folder disabled on a model", tester.test(model, "nodeKind", NO_ARGS, "FOLDER"));
    }

    @Test
    public void folderNodeMatchesFolderButNotModel() {
        StructuredEntry folder = entry(NodeKind.FOLDER);
        assertTrue("Delete Folder enabled on a folder", tester.test(folder, "nodeKind", NO_ARGS, "FOLDER"));
        assertFalse("Delete Model disabled on a folder", tester.test(folder, "nodeKind", NO_ARGS, "MODEL"));
    }

    @Test
    public void fileNodeMatchesNeitherModelNorFolder() {
        StructuredEntry file = entry(NodeKind.FILE);
        assertFalse(tester.test(file, "nodeKind", NO_ARGS, "MODEL"));
        assertFalse(tester.test(file, "nodeKind", NO_ARGS, "FOLDER"));
    }

    @Test
    public void matchIsCaseInsensitive() {
        assertTrue(tester.test(entry(NodeKind.MODEL), "nodeKind", NO_ARGS, "model"));
    }

    @Test
    public void unrelatedReceiverOrPropertyIsFalse() {
        assertFalse("non-StructuredEntry receiver", tester.test("not a node", "nodeKind", NO_ARGS, "MODEL"));
        assertFalse("wrong property name", tester.test(entry(NodeKind.MODEL), "somethingElse", NO_ARGS, "MODEL"));
        assertFalse("null expected value", tester.test(entry(NodeKind.MODEL), "nodeKind", NO_ARGS, null));
    }

    private static final Object[] NO_ARGS = new Object[0];

    private static StructuredEntry entry(NodeKind kind) {
        DirNode node = new DirNode(ModelElementId.fromString("n"), kind.name().toLowerCase() + "-1", kind, "/" + kind);
        return new StructuredEntry(null, node);
    }
}
