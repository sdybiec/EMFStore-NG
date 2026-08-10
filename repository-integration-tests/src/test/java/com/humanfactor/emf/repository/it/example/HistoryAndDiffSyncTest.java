package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.history.Diff;
import com.humanfactor.emf.repository.history.HistoryBrowser;
import com.humanfactor.emf.repository.history.VersionInfo;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's history & diff story (spec §6.3): after a few commits to the shared Gutenberg library,
 * a {@link HistoryBrowser} — the headless view-model an RCP history browser renders — exposes the change
 * <b>log</b> (each version's author, time, message, and a summary of what it changed) and the operation-level
 * <b>diff</b> between any two versions (the operations that transform one into the other, plus their counts).
 * Because Vellum versions <em>operations</em>, a diff is the exact edit that happened — not a re-derived
 * text delta — so the history reads as the real editing story: who changed which feature, when.
 *
 * <p>The browser and the repository share one {@link VersioningEngine}, so the log and diffs describe the
 * very commits the EMF clients made.
 */
class HistoryAndDiffSyncTest {

    private static final String PROJECT = "gutenberg";
    private final ModelElementId book0 = ModelElementId.fromString("b0");
    private final ModelElementId book1 = ModelElementId.fromString("b1");
    private final Instant when = Instant.ofEpochSecond(1_700);

    private EmfModelMapper mapper;
    private EPackage pkg;
    private RepositoryService service;
    private HistoryBrowser history;
    private VersionId v0;

    @BeforeEach
    void shareLibrary() throws Exception {
        mapper = new EmfModelMapper();
        ResourceSet serverSet = mapper.newResourceSet();
        pkg = GutenbergLibrary.metamodel(mapper, serverSet);
        Project serverModel = mapper.toProject(GutenbergLibrary.load(mapper, serverSet));

        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        service = new RepositoryService(engine);
        history = new HistoryBrowser(engine); // same engine → same versions the clients commit
        service.share(PROJECT, serverModel, new LogMessage("alice", when, "share the Gutenberg library"));
        v0 = service.headOf(PROJECT, Branch.DEFAULT);
    }

    @Test
    void theLogRecordsEachCommitsAuthorMessageAndChangeSummary() {
        VersionId v1 = commit("bob", "retitle b0",
                c -> c.setAttribute(book0, "title", "Grimms' Fairy Tales (annotated)"));      // 1 attribute change
        VersionId v2 = commit("carol", "recategorize b0 and retitle b1", c -> {
            c.setAttribute(book0, "category", "ScienceFiction");
            c.setAttribute(book1, "title", "Children's and Household Tales");
        });                                                                                   // 2 attribute changes

        List<VersionInfo> log = history.log(PROJECT, Branch.DEFAULT);
        assertEquals(List.of(v0, v1, v2), log.stream().map(VersionInfo::id).toList());
        assertEquals(List.of("alice", "bob", "carol"), log.stream().map(VersionInfo::author).toList());
        assertEquals(List.of(0, 1, 2), log.stream().map(VersionInfo::sequence).toList());
        assertEquals("retitle b0", log.get(1).message());

        // Each row summarizes what its commit changed.
        assertEquals(1, log.get(1).changes().attributeChanges());
        assertEquals(2, log.get(2).changes().attributeChanges());
        assertEquals(2, log.get(2).changes().primitives());

        // A row's summary is exactly the diff from its parent — the log is a diff per step.
        assertEquals(history.diff(PROJECT, v0, v1).summary(), log.get(1).changes());
    }

    @Test
    void aDiffIsTheExactOperationsBetweenTwoVersions() {
        VersionId v1 = commit("bob", "retitle b0",
                c -> c.setAttribute(book0, "title", "Grimms' Fairy Tales (annotated)"));
        VersionId v2 = commit("carol", "recategorize b0 and retitle b1", c -> {
            c.setAttribute(book0, "category", "ScienceFiction");
            c.setAttribute(book1, "title", "Children's and Household Tales");
        });

        // The single step v1 → v2 is bob-then-carol's two edits, with their real elements and features.
        Diff step = history.diff(PROJECT, v1, v2);
        assertEquals(2, step.operations().size());
        assertEquals(2, step.summary().attributeChanges());
        assertTrue(step.operations().stream().anyMatch(op -> op instanceof AttributeOperation a
                && a.modelElementId().equals(book0) && a.featureName().equals("category")
                && "ScienceFiction".equals(a.newValue())));
        assertTrue(step.operations().stream().anyMatch(op -> op instanceof AttributeOperation a
                && a.modelElementId().equals(book1) && a.featureName().equals("title")));

        // The whole history v0 → v2 accumulates every edit made so far.
        Diff full = history.diff(PROJECT, v0, v2);
        assertEquals(3, full.operations().size());
        assertEquals(3, full.summary().attributeChanges());
    }

    // ---- helpers ---------------------------------------------------------------

    @FunctionalInterface
    private interface Edit {
        void apply(ApiChangeRecorder recorder);
    }

    /** Checks out the current head, applies an edit, and commits it as {@code author}; returns the new version. */
    private VersionId commit(String author, String message, Edit edit) {
        CheckoutResult co = service.checkout(PROJECT, Branch.DEFAULT);
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = mapper.toResource(co.project(), pkg, rs, URI.createURI(author + ".library"));
        ProjectSpace space = new ProjectSpace(PROJECT, new EmfProject(resource, pkg), co.version());
        SynchronizationController controller = new SynchronizationController(service, space);
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);

        edit.apply(recorder);
        return controller.commit(new LogMessage(author, when, message)).newVersion();
    }
}
