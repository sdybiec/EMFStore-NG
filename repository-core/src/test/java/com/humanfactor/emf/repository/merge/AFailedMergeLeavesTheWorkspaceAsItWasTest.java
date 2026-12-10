package com.humanfactor.emf.repository.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Every merge runs on an overlay and is written into the workspace only once it has finished (design note
 * {@code metamodel-aware-merging.md}, step 2). So a merge that fails partway — here, a policy whose synthesized
 * operation throws while phase 2 applies it, after the local batch was rewound and the incoming span applied — leaves
 * the workspace exactly as it was: the local edit still there, the incoming one not. Merging in place, the workspace was
 * left wherever the failure stopped it.
 */
class AFailedMergeLeavesTheWorkspaceAsItWasTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");

    @Test
    void aMergeThatThrowsInPhaseTwoWritesNothing() {
        InMemoryProject workspace = new InMemoryProject();
        workspace.addElement(ModelElement.create(BOOK, "Book"));
        workspace.element(BOOK).setAttribute("title", "base");
        AbstractOperation mine = new AttributeOperation(BOOK, "title", "base", "mine");
        mine.apply(workspace);
        Project before = workspace.copy();

        HeadlessMergePolicy failing = new HeadlessMergePolicy() {
            @Override
            public MergeChoice decide(Decision decision) {
                return MergeChoice.ACCEPT_INCOMING;
            }

            @Override
            public MergeResolution resolve(Decision decision) {
                return MergeResolution.synthesize(List.of(new AbstractOperation() {
                    @Override
                    public void apply(Project project) {
                        throw new IllegalStateException("a join that cannot apply");
                    }

                    @Override
                    public AbstractOperation reverse() {
                        return this;
                    }

                    @Override
                    public ModelElementId modelElementId() {
                        return BOOK;
                    }
                }));
            }
        };

        assertThrows(IllegalStateException.class, () -> new Merger().merge(workspace, List.of(mine),
                List.of(new AttributeOperation(BOOK, "title", "base", "theirs")), failing));
        assertEquals(before, workspace, "the failed merge wrote into the workspace");
        assertEquals("mine", workspace.element(BOOK).getAttribute("title"));
    }
}
