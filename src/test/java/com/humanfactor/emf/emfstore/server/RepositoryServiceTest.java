package com.humanfactor.emf.emfstore.server;

import com.humanfactor.emf.emfstore.change.ChangePackage;
import com.humanfactor.emf.emfstore.change.LogMessage;
import com.humanfactor.emf.emfstore.model.InMemoryProject;
import com.humanfactor.emf.emfstore.model.ModelElement;
import com.humanfactor.emf.emfstore.model.ModelElementId;
import com.humanfactor.emf.emfstore.server.RepositoryService.CheckoutResult;
import com.humanfactor.emf.emfstore.version.Branch;
import com.humanfactor.emf.emfstore.version.Version;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RepositoryServiceTest {

    private static final String P = "proj";
    private final ModelElementId e = ModelElementId.fromString("e");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "msg");

    private RepositoryService service;

    @BeforeEach
    void setUp() {
        service = new RepositoryService(new InMemoryPersistenceProvider());
    }

    private InMemoryProject initial() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(e, "Book"));
        return p;
    }

    private ChangePackage setTitle(Object oldValue, Object newValue) {
        return new ChangePackage(List.of(new com.humanfactor.emf.emfstore.operation.AttributeOperation(
                e, "title", oldValue, newValue)), log);
    }

    @Test
    void shareCheckoutRoundTrip() {
        service.share(P, initial(), log);
        service.commit(P, Branch.DEFAULT, setTitle(null, "A"), log);

        CheckoutResult head = service.checkout(P);
        assertEquals("A", head.project().element(e).getAttribute("title"));
    }

    @Test
    void checkoutSpecificVersion() {
        Version v0 = service.share(P, initial(), log);
        service.commit(P, Branch.DEFAULT, setTitle(null, "A"), log);

        CheckoutResult atV0 = service.checkoutVersion(P, v0.id());
        assertEquals(null, atV0.project().element(e).getAttribute("title"));
    }

    @Test
    void historyAndBranchesAreExposed() {
        service.share(P, initial(), log);
        service.commit(P, Branch.DEFAULT, setTitle(null, "A"), log);

        List<Version> history = service.getHistory(P, Branch.DEFAULT);
        assertEquals(List.of("v0", "v1"), history.stream().map(v -> v.id().value()).toList());
        assertEquals(1, service.getBranches(P).size());
        assertEquals(Branch.DEFAULT, service.getBranches(P).get(0).name());
    }
}
