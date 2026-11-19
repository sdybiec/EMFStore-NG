package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.api.CheckoutResult;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ApiChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.WorkspaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.sync.ControllerSyncGateway;
import com.humanfactor.emf.repository.event.InMemoryNotificationTransport;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import com.vellum.workbench.ui.actions.ShareActions;
import com.vellum.workbench.ui.services.AutoUpdateService;
import com.vellum.workbench.ui.services.SyncEngineService;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.emf.common.ui.viewer.IViewerProvider;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.EditingDomain;
import org.eclipse.emf.edit.domain.IEditingDomainProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.Viewer;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotShell;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.eclipse.swtbot.swt.finder.widgets.SWTBotTable;
import org.junit.Test;

/**
 * <b>A commit made on another client reaches the editor this workbench has open on that project.</b>
 *
 * <h2>The report this covers</h2>
 * Two workbenches share a model. One commits; the other's History view shows the new version and its open editor
 * keeps showing the old content. This is slice 0 of the work to make the editor and the project space share one
 * model: it states what the editor should do, against the real product, before anything is changed.
 *
 * <h2>Every link is the real one</h2>
 * An in-process server <b>with notifications</b>, so it pushes the version event the workbench's realtime
 * auto-update listens for (the other workbench tests' servers have none, which is why no test here had driven a
 * live update). The workbench's own {@link AutoUpdateService}, watching the shared project. The editor opened as a
 * user opens it. A second client, a separate login session of the same account, committing over HTTP.
 *
 * <h2>Two editors, clean and with an edit of their own</h2>
 * The generated EXTLibrary editor, which is what opening an Extended Library model picks, and Vellum's reflective
 * editor. The peer retitles book b2; the editor has book b4 selected, which nothing touches.
 *
 * <p><b>On a clean project</b> the update applies to the space and the editor is asked to follow. What it does:
 *
 * <ul>
 *   <li>the generated editor shows nothing new. It is not a {@code WorkspaceViewEditor}, so it is never asked, and
 *       it read the model once, when it opened;</li>
 *   <li>the reflective editor shows the commit, by rebuilding its model from the space. Every object it showed is
 *       replaced, and its selection is lost.</li>
 * </ul>
 *
 * <p><b>With an edit of its own pending</b> (the editor retitles b3) the update does not apply at all. The
 * workbench's sync gateway detects conflicts with {@code AlwaysConflictDetection} (spec section 8.3: any incoming
 * change against any pending one), so the auto-update offers the Merge Wizard even though the peer touched another
 * book. That is upstream of every editor, and of the shared-model work: no editor change reaches it.
 *
 * <h2>An edit made over a remote commit the editor never showed: a lost update, now refused</h2>
 * The peer retitles b2 and the update applies. This workbench's user then retitles b2 in the editor. In the
 * generated editor, which never showed the peer's title, that edit was recorded against the stale copy (it replaced
 * "b2" while the space held the peer's title), an attribute operation does not check the value it replaces, and the
 * commit went through with no warning: <b>the server lost the peer's change without anyone having seen it</b>. The
 * recorder now refuses an edit that does not fit the project ({@code StaleEditException}), and the workbench says
 * so in an "Edit not recorded" warning; the server keeps the peer's title. The reflective editor, which follows, is
 * the control: its edit fits, is recorded without a warning, and overwrites the peer's title knowingly.
 *
 * <h2>What is asserted plainly, and what is a known gap</h2>
 * Plainly, because it holds today and everything else stands on it: the update reached the project space and
 * recorded nothing; the wizard opens; declining it leaves the editor's own edit pending and shown.
 *
 * <p>Where the product does not do what it should yet, the assertion is wrapped in {@link KnownGap#stillOpen}, which
 * passes while it fails and fails once it passes. Which assertions are wrapped is observed, not predicted: the test
 * was first run with every assertion plain, and the wrapped ones are the ones that failed. Four gaps, each naming
 * the work expected to close it: the generated editor's content, the reflective editor's objects and its selection,
 * and the update that should apply despite an unrelated pending edit. The lost update was a fifth until the
 * stale-edit refusal closed it, and the wrapper announced that on the first run after, as it is meant to.
 */
public final class ARemoteCommitReachesTheOpenEditorTest extends WorkbenchBotTest {

    private static final String MODEL = "Extended Library";
    private static final long PATIENCE_MILLIS = 30_000;
    /** How long an editor gets to follow, once the space has the update, before it is judged not to. */
    private static final long FOLLOW_MILLIS = 5_000;
    private static final String PEER_TITLE = "retitled by the peer";
    private static final String OWN_TITLE = "retitled in this editor";
    private static final String USER_TITLE = "retitled by this workbench's user";

    private RepositoryHttpServer server;
    private RepositoryService service;
    private InMemoryNotificationTransport bus;
    private boolean realtimeWasEnabled;

    /** One editor open on a freshly shared project, with book b4 selected. */
    private record Opened(String projectId, ProjectSpace space, IEditorPart editor, EObject b4, VersionId shared) {
    }

    /** What a clean project left behind once the editor had its chance to follow. */
    private record Followed(String spaceB2, int pendingAfter, String shownB2, boolean b4IsTheSameObject,
                            boolean b4StillSelected) {
    }

    @Before
    public void realtimeOn() {
        realtimeWasEnabled = AutoUpdateService.get().isEnabled();
        AutoUpdateService.get().setEnabled(true);
    }

    @After
    public void tearDown() {
        cancelAnyMergeWizard();
        closeEditorsWithoutSaving();
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        AutoUpdateService.get().setEnabled(realtimeWasEnabled);
        if (server != null) {
            server.stop();
        }
        if (bus != null) {
            bus.close();
        }
    }

    // --- a clean project: the update applies, and the editor is asked to follow -------------------------------

    @Test
    public void theGeneratedEditorFollowsARemoteCommit() {
        Followed seen = followOnACleanProject(Editor.GENERATED);
        assertTheSpaceFollowed(seen);
        if (LIVE_SPACES) {
            // Live spaces (slice 4): the generated editor holds the space's own model, lent to its resource set, so
            // the update changed the objects it shows. Asserted plainly in this mode; the gap below stays open in the
            // default one, where it still edits a copy read once at load.
            assertTheEditorShowsThePeersCommit(seen);
            assertTheEditorKeptItsObjects(seen);
            return;
        }
        // Never asked: the generated editor is not a WorkspaceViewEditor, and it read the model once, at load.
        KnownGap.stillOpen("the generated editor shows a remote commit", "slice 4 (generated editors write through)",
                () -> assertTheEditorShowsThePeersCommit(seen));
        assertTheEditorKeptItsObjects(seen);
    }

    @Test
    public void theReflectiveEditorFollowsARemoteCommit() {
        Followed seen = followOnACleanProject(Editor.REFLECTIVE);
        assertTheSpaceFollowed(seen);
        assertTheEditorShowsThePeersCommit(seen);
        if (LIVE_SPACES) {
            // Live spaces (slice 3): the editor shows the space's own model, which the update changed in place, so
            // the objects and the selection it had are still there. Asserted plainly in this mode; the gaps below
            // stay open in the default one, where the editor still edits a copy.
            assertTheEditorKeptItsObjects(seen);
            return;
        }
        // It follows by rebuilding its model from the space, so every object it showed is replaced.
        KnownGap.stillOpen("the reflective editor keeps the objects it showed across a remote commit",
                "slice 3 (the reflective editor writes through)",
                () -> assertTrue("the editor replaced the object for book b4, which the commit did not touch",
                        seen.b4IsTheSameObject()));
        KnownGap.stillOpen("the reflective editor keeps its selection across a remote commit",
                "slice 3 (the reflective editor writes through)",
                () -> assertTrue("the editor lost its selection of book b4, which the commit did not touch",
                        seen.b4StillSelected()));
    }

    // --- this workbench's own sync in flight: the update waits for it ------------------------------------------

    /**
     * A commit announces itself to every watcher, this workbench included, and the announcement can arrive while the
     * commit is still in flight. The update it set off then fetched against the base the commit was about to move,
     * and the user saw "the workspace moved from v0 to v1 between fetching this update and applying it" as an
     * unhandled event-loop exception after moving writers and committing. A peer's commit is the same event, so it
     * stands in for one here: while the project is marked as syncing, which the Commit, Update and Sync handlers now
     * all do, the update is held, and it applies once the mark is cleared. The headless half of the rule, including
     * the check repeated on the UI thread, is AutoUpdaterTest's; this is the wiring.
     */
    @Test
    public void anUpdateArrivingDuringTheProjectsOwnSyncWaitsForItThenApplies() {
        Opened opened = open(Editor.REFLECTIVE, false);
        String projectId = opened.projectId();
        onUiThread((VoidResult) () -> SyncEngineService.get().markSyncing(projectId));
        try {
            assertTrue("marking the project as syncing did not take, so this test cannot hold anything",
                    onUiThread((Result<Boolean>) () -> SyncEngineService.get().isSyncing(projectId)));
            VersionId peerVersion = commitAsThePeer(projectId);

            assertFalse("the update ran while this workbench's own sync of the project was in flight",
                    eventually(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                            HELD_MILLIS));

            onUiThread((VoidResult) () -> SyncEngineService.get().clearSyncing(projectId));
            awaitUntil(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                    () -> "the held update never ran once the sync was over; the base is "
                            + onUiThread((Result<VersionId>) opened.space()::baseVersion).value());
        } finally {
            onUiThread((VoidResult) () -> SyncEngineService.get().clearSyncing(projectId));
        }
    }

    /** How long a held update is watched for not applying. The follow tests above see an update land well inside it. */
    private static final long HELD_MILLIS = 3_000;

    // --- an edit of the editor's own pending: today the update does not apply at all --------------------------

    @Test
    public void theGeneratedEditorWithAnEditOfItsOwnIsOfferedTheMerge() {
        offeredTheMergeWithAnEditOfItsOwn(Editor.GENERATED);
    }

    @Test
    public void theReflectiveEditorWithAnEditOfItsOwnIsOfferedTheMerge() {
        offeredTheMergeWithAnEditOfItsOwn(Editor.REFLECTIVE);
    }

    /**
     * With an edit of its own pending, a remote commit is not applied. The workbench's sync gateway detects
     * conflicts with {@code AlwaysConflictDetection} (spec section 8.3's coarse default: any incoming change against
     * any pending one), so the auto-update reports a conflict and offers the Merge Wizard, even though the peer
     * touched a different book. Whether the editor follows is therefore not reached, and no editor change can reach
     * it: the gap is upstream. Asserted as it is, plainly, with the update that should have applied as the known
     * gap, so that finer detection landing is noticed here too.
     */
    private void offeredTheMergeWithAnEditOfItsOwn(Editor kind) {
        Opened opened = open(kind, true);
        onUiThread((VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) opened.editor()).getEditingDomain();
            domain.getCommandStack().execute(SetCommand.create(domain, shown(opened.editor(), "b3"),
                    EXTLibraryPackage.Literals.BOOK__TITLE, OWN_TITLE));
        });
        assertEquals("the editor's own edit did not reach the pending list", 1,
                (int) onUiThread((Result<Integer>) () -> opened.space().pendingOperations().size()));

        VersionId peerVersion = commitAsThePeer(opened.projectId());

        if (LIVE_SPACES) {
            // F2: a live space's gateways use the fine-grained gate, so a commit that touches nothing the editor edited
            // is integrated under its edit, by a merge that re-records it, and no wizard opens. The editor shows both.
            awaitUntil(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                    () -> "the peer's commit was not applied under the editor's own edit; the base is still "
                            + onUiThread((Result<VersionId>) opened.space()::baseVersion).value());
            eventually(() -> PEER_TITLE.equals(onUiThread((Result<String>) () -> titleShown(opened.editor(), "b2"))),
                    FOLLOW_MILLIS);
            onUiThread((VoidResult) () -> {
                assertEquals("the editor does not show the peer's commit", PEER_TITLE, titleShown(opened.editor(), "b2"));
                assertEquals("the editor lost its own edit", OWN_TITLE, titleShown(opened.editor(), "b3"));
                assertEquals("the editor's own edit is not exactly what is pending", 1,
                        opened.space().pendingOperations().size());
                assertSame("the editor replaced the object for book b4", opened.b4(), shown(opened.editor(), "b4"));
            });
            assertTrue("a Merge Wizard opened for a commit that touched nothing the editor edited",
                    java.util.Arrays.stream(bot.shells()).noneMatch(shell -> shell.getText().startsWith("Merge — ")));
            return;
        }

        SWTBotShell wizard = bot.shell("Merge — " + opened.projectId());
        KnownGap.stillOpen("a remote commit touching nothing the editor edited applies while it has an edit of its "
                + "own", "conflict detection finer than AlwaysConflictDetection",
                () -> assertEquals("the peer's commit was not applied", peerVersion,
                        onUiThread((Result<VersionId>) opened.space()::baseVersion)));
        wizard.bot().button("Cancel").click();

        // Declined: nothing moved, and the editor still shows its own edit over the version it had.
        onUiThread((VoidResult) () -> {
            assertEquals("declining the merge moved the base", opened.shared(), opened.space().baseVersion());
            assertEquals("declining the merge lost the editor's own edit", 1,
                    opened.space().pendingOperations().size());
            assertEquals("the editor lost its own edit", OWN_TITLE, titleShown(opened.editor(), "b3"));
            assertEquals("the editor shows a commit that was not merged", "b2", titleShown(opened.editor(), "b2"));
            assertSame("the editor replaced the object for book b4", opened.b4(), shown(opened.editor(), "b4"));
        });
    }

    // --- a real conflict, resolved in the wizard, with the editor open on the live model (slice 5) --------------

    @Test
    public void aConflictResolvedKeepingTheirsIsShownInTheOpenReflectiveEditor() {
        resolveAConflictWithTheEditorOpen(Editor.REFLECTIVE, false);
    }

    @Test
    public void aConflictResolvedKeepingMineIsShownInTheOpenGeneratedEditor() {
        resolveAConflictWithTheEditorOpen(Editor.GENERATED, true);
    }

    /**
     * The editor retitles b2, the peer retitles b2 too, and the auto-update offers the Merge Wizard, which the user
     * finishes keeping one side. With live spaces on, the merge is applied to the model the editor shows, on the display
     * thread (slice 2b), with its recorder dropping what the merge applies (slice 3): so the editor shows the chosen
     * title on the <em>same</em> object, keeps book b4's object, records nothing of the merge as an edit of its own,
     * and no longer offers to undo a command whose base the merge moved.
     *
     * <p>What is pending afterwards is what the choice says: keeping theirs leaves nothing; keeping mine leaves my edit,
     * re-recorded on the new base, uncommitted, because the auto-update path merges and does not commit.
     *
     * <p>Live spaces only: with them off the editor shows a copy, and how a copy follows a merge is the machinery slice 6
     * is to delete, not what this slice is about.
     */
    private void resolveAConflictWithTheEditorOpen(Editor kind, boolean keepMine) {
        Assume.assumeTrue("live models are off", LIVE_SPACES);
        Opened opened = open(kind, true);
        int breachesBefore = com.vellum.workbench.ui.session.WorkspaceProjections.breaches().size();
        EObject b2 = onUiThread((Result<EObject>) () -> shown(opened.editor(), "b2"));
        onUiThread((VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) opened.editor()).getEditingDomain();
            domain.getCommandStack().execute(SetCommand.create(domain, b2, EXTLibraryPackage.Literals.BOOK__TITLE,
                    OWN_TITLE));
        });
        assertEquals("the editor's own edit did not reach the pending list", 1,
                (int) onUiThread((Result<Integer>) () -> opened.space().pendingOperations().size()));

        VersionId peerVersion = commitAsThePeer(opened.projectId()); // retitles b2: a real conflict

        SWTBotShell wizard = bot.shell("Merge — " + opened.projectId());
        wizard.activate();
        SWTBotTable rows = wizard.bot().table();
        assertEquals("the same title edited on both sides should be exactly one row", 1, rows.rowCount());
        rows.select(0);
        wizard.bot().button(keepMine ? "Keep Mine" : "Keep Theirs").click();
        wizard.bot().button("Finish").click();
        // Wait for the wizard to close: SWTBot's click returns before performFinish does (it spins a nested modal
        // loop), and a test that runs on while it is still open races it to the end, then its teardown tries to close
        // a wizard mid-operation, which asks a question nobody answers. MergeWizardAppliesOffTheDisplayThreadTest
        // records the same race; this test hung on it once before waiting.
        bot.waitUntil(org.eclipse.swtbot.swt.finder.waits.Conditions.shellCloses(wizard), PATIENCE_MILLIS);

        awaitUntil(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                () -> "the merge did not take the space to the peer's version");
        String chosen = keepMine ? OWN_TITLE : PEER_TITLE;
        eventually(() -> chosen.equals(onUiThread((Result<String>) () -> titleShown(opened.editor(), "b2"))),
                FOLLOW_MILLIS);
        onUiThread((VoidResult) () -> {
            assertEquals("the editor does not show the side the user kept", chosen, titleShown(opened.editor(), "b2"));
            assertSame("the merge replaced the object for b2, the book it changed", b2, shown(opened.editor(), "b2"));
            assertSame("the merge replaced the object for b4, a book it did not touch", opened.b4(),
                    shown(opened.editor(), "b4"));
            assertEquals("what is pending after the merge is not what keeping " + (keepMine ? "mine" : "theirs")
                            + " leaves: " + opened.space().pendingOperations(), keepMine ? 1 : 0,
                    opened.space().pendingOperations().size());
            assertTrue("undo is still offered for a command whose base the merge moved",
                    !((IEditingDomainProvider) opened.editor()).getEditingDomain().getCommandStack().canUndo());
        });
        // Every step of the way (reading the conflicts, describing them, merging, applying) touched the live model
        // only on its thread. Report mode logs a breach and carries on, so this is the line that makes one fail here.
        java.util.List<IllegalStateException> breaches = com.vellum.workbench.ui.session.WorkspaceProjections.breaches();
        assertEquals("the conflict's path touched the live model off its thread: "
                        + breaches.subList(breachesBefore, breaches.size()), breachesBefore, breaches.size());
    }

    // --- an edit made after a remote commit: does it overwrite what its author never saw? ---------------------

    /**
     * What an edit made over a remote commit did: whether it was recorded (and against what) or refused with a
     * warning, and what the server held afterwards. {@code recordedOldValue} is null when the edit was refused.
     */
    private record Overwrote(String spaceB2BeforeTheEdit, boolean editorShowedThePeersTitle, boolean recorded,
                             Object recordedOldValue, boolean refusalShown, String headB2) {
    }

    @Test
    public void anEditInTheGeneratedEditorDoesNotSilentlyOverwriteARemoteCommit() {
        Overwrote seen = editOverARemoteCommit(Editor.GENERATED);
        if (LIVE_SPACES) {
            // Live spaces (slice 4): the editor followed, so it edits what the project holds and its edit fits, as
            // the reflective editor's does. A refusal here would be a false one.
            assertTrue("an edit in a generated editor on the live model was refused as stale", seen.recorded());
            assertTrue("a warning was shown for an edit that was recorded", !seen.refusalShown());
            assertTheEditReplacedWhatTheSpaceHeld(seen);
            assertNoRemoteChangeIsLostUnseen(seen);
            return;
        }
        assertEquals("the peer's commit was not in the project space when the user edited", PEER_TITLE,
                seen.spaceB2BeforeTheEdit());
        assertTrue("the edit made against the stale editor was recorded instead of refused", !seen.recorded());
        assertTrue("the edit was refused without the user being told", seen.refusalShown());
        // This was the data-loss defect, wrapped as a known gap until the stale-edit refusal closed it.
        assertNoRemoteChangeIsLostUnseen(seen);
    }

    @Test
    public void anEditInTheReflectiveEditorDoesNotSilentlyOverwriteARemoteCommit() {
        Overwrote seen = editOverARemoteCommit(Editor.REFLECTIVE);
        // An editor that followed edits what the project holds, so its edit fits and must not be refused.
        assertTrue("an edit in an editor that followed the remote commit was refused as stale", seen.recorded());
        assertTrue("a warning was shown for an edit that was recorded", !seen.refusalShown());
        assertTheEditReplacedWhatTheSpaceHeld(seen);
        assertNoRemoteChangeIsLostUnseen(seen);
    }

    /**
     * The peer retitles b2 and the update applies; then this workbench's user retitles b2 in the editor. A recorded
     * edit is committed through the real Commit dialog; a refused one is acknowledged at its warning, and there is
     * nothing to commit.
     */
    private Overwrote editOverARemoteCommit(Editor kind) {
        Opened opened = open(kind, false);
        VersionId peerVersion = commitAsThePeer(opened.projectId());
        awaitUntil(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                () -> "the workbench never applied the peer's commit " + peerVersion.value());
        eventually(() -> PEER_TITLE.equals(onUiThread((Result<String>) () -> titleShown(opened.editor(), "b2"))),
                FOLLOW_MILLIS);
        String spaceBefore = onUiThread((Result<String>) () -> titleIn(opened.space().project(), "b2"));
        boolean showed = PEER_TITLE.equals(onUiThread((Result<String>) () -> titleShown(opened.editor(), "b2")));

        onUiThread((VoidResult) () -> {
            EditingDomain domain = ((IEditingDomainProvider) opened.editor()).getEditingDomain();
            domain.getCommandStack().execute(SetCommand.create(domain, shown(opened.editor(), "b2"),
                    EXTLibraryPackage.Literals.BOOK__TITLE, USER_TITLE));
        });
        boolean recorded = onUiThread((Result<Boolean>) () -> opened.space().hasPendingOperations());
        Object recordedOld = null;
        boolean refusalShown = false;
        if (recorded) {
            recordedOld = onUiThread((Result<Object>) () -> recordedOldValue(opened.space(), "b2", USER_TITLE));
            commitThroughTheDialog(opened.projectId(), "Retitled b2");
            awaitUntil(() -> onUiThread((Result<Boolean>) () -> !opened.space().hasPendingOperations()),
                    () -> "the user's edit was not committed: operations are still pending");
        } else {
            SWTBotShell warning = bot.shell("Edit not recorded"); // RecorderSettings.EDIT_NOT_RECORDED
            refusalShown = true;
            warning.bot().button("OK").click();
        }
        String head = titleIn(service.checkout(opened.projectId()).project(), "b2");
        return new Overwrote(spaceBefore, showed, recorded, recordedOld, refusalShown, head);
    }

    /** The ground: the peer's title really was in the space when the user edited. Then what the edit recorded. */
    private static void assertTheEditReplacedWhatTheSpaceHeld(Overwrote seen) {
        assertEquals("the peer's commit was not in the project space when the user edited", PEER_TITLE,
                seen.spaceB2BeforeTheEdit());
        assertEquals("the edit recorded a value it replaced that the project space did not hold: it was made "
                + "against a stale copy", seen.spaceB2BeforeTheEdit(), seen.recordedOldValue());
    }

    /**
     * What a user is owed: a commit does not remove a remote change that the author's editor never showed them.
     * Either the editor showed the peer's title before the edit, so overwriting it was a choice, or the server
     * still holds it.
     */
    private static void assertNoRemoteChangeIsLostUnseen(Overwrote seen) {
        assertTrue("the commit replaced the peer's title on the server with the user's, and the user's editor never "
                + "showed the peer's title: a remote change was lost without anyone seeing it. The server holds '"
                + seen.headB2() + "'", seen.editorShowedThePeersTitle() || PEER_TITLE.equals(seen.headB2()));
    }

    /** The old value the edit that set {@code id}'s title to {@code newValue} recorded, from the pending list. */
    private static Object recordedOldValue(ProjectSpace space, String id, String newValue) {
        for (AbstractOperation op : space.pendingOperations()) {
            List<AbstractOperation> flat = op instanceof CompositeOperation composite
                    ? composite.subOperationsStar() : List.of(op);
            for (AbstractOperation leaf : flat) {
                if (leaf instanceof AttributeOperation attribute && id.equals(attribute.modelElementId().value())
                        && newValue.equals(attribute.newValue())) {
                    return attribute.oldValue();
                }
            }
        }
        throw new AssertionError("no pending edit set " + id + " to '" + newValue + "': " + space.pendingOperations());
    }

    // --- assertions -------------------------------------------------------------------------------------------

    /** The ground the editor assertions stand on. Plain: it holds today. */
    private static void assertTheSpaceFollowed(Followed seen) {
        assertEquals("the remote commit did not reach this workbench's project space", PEER_TITLE, seen.spaceB2());
        assertEquals("applying a remote commit recorded something as a local edit", 0, seen.pendingAfter());
    }

    private static void assertTheEditorShowsThePeersCommit(Followed seen) {
        assertEquals("the open editor does not show the peer's commit", PEER_TITLE, seen.shownB2());
    }

    /** Book b4 is untouched by the commit, so the editor must still show the very object it showed, selected. */
    private static void assertTheEditorKeptItsObjects(Followed seen) {
        assertTrue("the editor replaced the object for book b4, which the commit did not touch",
                seen.b4IsTheSameObject());
        assertTrue("the editor lost its selection of book b4, which the commit did not touch", seen.b4StillSelected());
    }

    // --- the scenario -----------------------------------------------------------------------------------------

    /** Whether project spaces open as live models in this run: the default, off with -Dvellum.structuredSpaces=false. */
    private static final boolean LIVE_SPACES = com.vellum.workbench.ui.session.WorkspaceProjections.liveSpaces();

    private enum Editor { GENERATED, REFLECTIVE }

    private Followed followOnACleanProject(Editor kind) {
        Opened opened = open(kind, false);
        VersionId peerVersion = commitAsThePeer(opened.projectId());

        // Wait for the update to reach the space, then give the editor its chance to follow.
        awaitUntil(() -> peerVersion.equals(onUiThread((Result<VersionId>) opened.space()::baseVersion)),
                () -> "the workbench never applied the peer's commit " + peerVersion.value() + "; its base is "
                        + onUiThread((Result<VersionId>) opened.space()::baseVersion).value());
        eventually(() -> PEER_TITLE.equals(onUiThread((Result<String>) () -> titleShown(opened.editor(), "b2"))),
                FOLLOW_MILLIS);

        return onUiThread((Result<Followed>) () -> new Followed(
                titleIn(opened.space().project(), "b2"), opened.space().pendingOperations().size(),
                titleShown(opened.editor(), "b2"), shown(opened.editor(), "b4") == opened.b4(),
                selected(opened.editor(), opened.b4())));
    }

    /** A live server, this workbench connected and watching a freshly shared library, open in {@code kind}. */
    private Opened open(Editor kind, boolean ownEdit) {
        WorkspaceView workspace = WorkbenchSession.workspaceView();
        Assume.assumeTrue("the workspace must be loaded", workspace != null && workspace.isLoaded());

        // 1. A live server that pushes version events, and this workbench connected to it.
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        bus = new InMemoryNotificationTransport();
        service = new RepositoryService(new InMemoryPersistenceProvider()).withNotifications(bus);
        server = new RepositoryHttpServer(new SecuredRepositoryService(service, sessions,
                new AclAuthorizationStrategy()), sessions, 0).withWorkerThreads(16).withNotifications(bus).start();
        RepositorySession session = RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
        onUiThread((VoidResult) () -> WorkbenchSession.setRepositorySession(session));

        // 2. A library of four books, shared, and watched by this workbench's auto-update.
        String projectId = GeneratedEditorOpenTest.uniqueProjectId(workspace, "remote-commit-" + kind.name()
                .toLowerCase() + (ownEdit ? "-own-edit" : ""));
        provisionBooks(workspace, projectId);
        ProjectSpaceView node = workspace.project(projectId).orElseThrow();
        VersionId shared = onUiThread((Result<VersionId>) () ->
                ShareActions.shareLocal(session, workspace, node, projectId, "Initial share"));
        awaitUntil(() -> AutoUpdateService.get().isWatching(projectId),
                () -> "the workbench's auto-update never started watching " + projectId);

        // 3. Open it as a user would, and select book b4.
        IEditorPart editor = onUiThread((Result<IEditorPart>) () -> openEditor(kind, projectId));
        // The generated editor has no current viewer until one of its viewer panes gains focus, and under xvfb, with
        // no window manager, nothing gives the workbench window focus unless it is forced (as the reorder test does).
        onUiThread((VoidResult) () -> {
            PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell().forceActive();
            editor.setFocus();
        });
        awaitUntil(() -> onUiThread((Result<Boolean>) () -> viewerOf(editor) != null),
                () -> "the editor never showed a viewer");
        EObject b4 = onUiThread((Result<EObject>) () -> shown(editor, "b4"));
        onUiThread((VoidResult) () -> viewerOf(editor).setSelection(new StructuredSelection(b4), true));
        assertTrue("could not select book b4 in the editor before the remote commit",
                onUiThread((Result<Boolean>) () -> selected(editor, b4)));
        return new Opened(projectId, node.open(), editor, b4, shared);
    }

    private VersionId commitAsThePeer(String projectId) {
        RepositoryHttpClient peer = new RepositoryHttpClient(URI.create("http://localhost:" + server.port()),
                HttpClient.newHttpClient());
        // The same account in a separate session: the sharer is the project's only reader, and what matters here is
        // a second client, which a second login is. Its commit reaches the workbench only as a version event.
        peer.login("alice", "pw");
        CheckoutResult checkout = peer.checkout(projectId, Branch.DEFAULT);
        ProjectSpace space = new ProjectSpace(projectId, checkout.project(), checkout.version());
        ApiChangeRecorder recorder = new ApiChangeRecorder();
        recorder.install(space);
        recorder.setAttribute(ModelElementId.fromString("b2"), "title", PEER_TITLE);
        return new ControllerSyncGateway(peer, space).commit(new LogMessage("alice", Instant.now(), "retitle b2"))
                .newVersion();
    }

    // --- reading the editor and the space ---------------------------------------------------------------------

    private static IEditorPart openEditor(Editor kind, String projectId) {
        IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
        try {
            return switch (kind) {
                case GENERATED -> new ModelEditorOpener().open(page, projectId, MODEL, EXTLibraryPackage.eNS_URI,
                        null);
                case REFLECTIVE -> page.openEditor(new ReflectiveModelEditorInput(projectId, MODEL,
                        EXTLibraryPackage.eNS_URI), ModelEditorOpener.REFLECTIVE_EDITOR_ID);
            };
        } catch (Exception opening) {
            throw new AssertionError("opening the model failed: " + opening.getMessage(), opening);
        }
    }

    /** The object the editor shows for element {@code id}. Call on the UI thread. */
    private static EObject shown(IEditorPart editor, String id) {
        for (Resource resource : ((IEditingDomainProvider) editor).getEditingDomain().getResourceSet().getResources()) {
            if (resource instanceof XMIResource xmi && xmi.getEObject(id) != null) {
                return xmi.getEObject(id);
            }
        }
        throw new AssertionError("the editor shows no element " + id);
    }

    private static String titleShown(IEditorPart editor, String id) {
        return ((Book) shown(editor, id)).getTitle();
    }

    private static Viewer viewerOf(IEditorPart editor) {
        if (editor instanceof IViewerProvider provider) {
            return provider.getViewer();
        }
        return (Viewer) editor.getSite().getSelectionProvider();
    }

    private static boolean selected(IEditorPart editor, EObject object) {
        return viewerOf(editor).getSelection() instanceof IStructuredSelection selection
                && selection.toList().contains(object);
    }

    /** A project's title for book {@code id}, as a rebuilt editor would show it. */
    private static String titleIn(Project project, String id) {
        EmfModelMapper mapper = new EmfModelMapper();
        XMIResource rebuilt = mapper.toResource(EmfModelMapper.domainOnly(project), EXTLibraryPackage.eINSTANCE,
                mapper.newResourceSet(EXTLibraryPackage.eINSTANCE),
                org.eclipse.emf.common.util.URI.createURI("rebuilt.xmi"));
        return ((Book) rebuilt.getEObject(id)).getTitle();
    }

    private static void provisionBooks(WorkspaceView workspace, String projectId) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet resourceSet = mapper.newResourceSet(EXTLibraryPackage.eINSTANCE);
        XMIResource resource = (XMIResource) resourceSet.createResource(
                org.eclipse.emf.common.util.URI.createURI("books.xmi"));
        Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
        library.setName("Remote Commit Library");
        resource.setID(library, "lib");
        resource.getContents().add(library);
        for (String id : List.of("b1", "b2", "b3", "b4")) {
            Book book = EXTLibraryFactory.eINSTANCE.createBook();
            book.setTitle(id);
            resource.setID(book, id);
            library.getStock().add(book);
        }
        Project project = mapper.toStructuredProject(resource, MODEL, EXTLibraryPackage.eNS_URI);
        onUiThread((VoidResult) () -> workspace.createLocal(projectId, projectId, project));
    }

    /** A test that failed with the wizard open must not leave it modal over the next test. */
    private static void cancelAnyMergeWizard() {
        onUiThread((VoidResult) () -> {
            for (org.eclipse.swt.widgets.Shell shell : org.eclipse.swt.widgets.Display.getCurrent().getShells()) {
                if (!shell.isDisposed() && shell.getText().startsWith("Merge — ")) {
                    shell.close();
                }
            }
        });
    }

    // --- waiting ----------------------------------------------------------------------------------------------

    private static void awaitUntil(BooleanSupplier condition, Supplier<String> failure) {
        if (!eventually(condition, PATIENCE_MILLIS)) {
            throw new AssertionError(failure.get());
        }
    }

    /** Whether {@code condition} held within {@code millis}. Polls off the UI thread. */
    private static boolean eventually(BooleanSupplier condition, long millis) {
        long deadline = System.currentTimeMillis() + millis;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                return false;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }
}
