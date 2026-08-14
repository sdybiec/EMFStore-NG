package com.humanfactor.emf.repository.clientkit.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The view-models source the change tree's {@link NameResolver} from their own change set: the Commit dialog overlays
 * the <em>pending</em> operations' captured names, the Update dialog the <em>incoming</em> ones — so a created/deleted
 * element resolves on the right side and does not leak across.
 */
class ChangeDescriptionWiringTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    private static ModelElement element(String id, String type, String name) {
        InMemoryModelElement e = new InMemoryModelElement(id(id), type);
        e.setAttribute("name", name);
        return e;
    }

    @Test
    void commitResolverOverlaysPendingCaptures() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(new CreateDeleteOperation(List.of(element("d1", "Invoice", "2013-456")), true));

        NameResolver resolver = new CommitViewModel("P", gateway).nameResolver();
        assertEquals("Invoice 2013-456", resolver.nameOf(id("d1")), "a locally-deleted element resolves");
    }

    @Test
    void updateResolverOverlaysIncomingCapturesAndStaysSeparateFromCommit() {
        FakeSyncGateway gateway = new FakeSyncGateway();
        gateway.pending = List.of(); // no local captures
        UpdatePreview preview = new UpdatePreview(null, null,
                List.of(new CreateDeleteOperation(List.of(element("r1", "Employee", "Remote User")), false)), 1);

        assertEquals("Employee Remote User", new UpdateViewModel(gateway).nameResolver(preview).nameOf(id("r1")),
                "a remotely-created element resolves from the incoming capture");
        assertEquals("r1", new CommitViewModel("P", gateway).nameResolver().nameOf(id("r1")),
                "the commit resolver, sourced from pending, does not see the incoming element");
    }
}
