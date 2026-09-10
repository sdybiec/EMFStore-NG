package com.humanfactor.emf.swt.editor;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.clientkit.ProjectSpaceView;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Live SWT smoke test for the tabbed {@link VellumShell} — compiled and run only under the {@code swt} profile, and only
 * with a display (headless CI wraps it in {@code xvfb-run}). It seeds two demo LOCAL projects through the real
 * {@link com.humanfactor.emf.repository.clientkit.WorkspaceView}, then proves the multi-editor behaviour: opening two
 * projects yields two tabs, the shared property sheet and Model menu retarget to the active tab, re-opening a project
 * re-selects its tab (not a duplicate), and closing removes a tab.
 */
class VellumShellSwtSmokeTest {

    private Display display;
    private Shell shell;
    private Path root;
    private VellumEditorSession session;
    private EPackage metamodel;

    @BeforeEach
    void setUp() throws Exception {
        try {
            display = Display.getDefault();
        } catch (SWTError noDisplay) {
            Assumptions.abort("no SWT display available (run under xvfb): " + noDisplay.getMessage());
        } catch (LinkageError noNativeSwt) {
            // A missing *display* is an SWTError. A missing SWT NATIVE LIBRARY is not: it surfaces as
            // UnsatisfiedLinkError inside Display's static initializer — so ExceptionInInitializerError on the
            // first touch and NoClassDefFoundError on every one after, both LinkageErrors and neither an SWTError.
            // Catching only SWTError made this class ERROR rather than skip on any box without the GTK/Cocoa
            // natives, which is most containers, while the README promised `-Pswt test` stayed green headless.
            // Kept distinct from the branch above because the two need different fixes: install a display, or
            // install the platform's SWT fragment.
            Assumptions.abort("SWT native library unavailable on this platform (the OS-specific SWT fragment is "
                    + "missing or cannot load here): " + noNativeSwt);
        }
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        root = Files.createTempDirectory("vellum-shell-test");
        metamodel = VellumShell.buildLibraryMetamodel();
        session = new VellumEditorSession(new SwtUiExecutor(display), root);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.close();
        }
        if (shell != null && !shell.isDisposed()) {
            shell.dispose();
        }
        pumpEvents();
    }

    @Test
    void tabsOpenPerProjectAndTheSharedPropertySheetFollowsTheActiveEditor() {
        ProjectSpaceView first = VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");
        ProjectSpaceView second = VellumShell.seedProject(session.workspace(), metamodel, "p2", "Bodleian Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        pumpEvents();

        // Navigator lists both seeded projects (top-level tree rows); nothing open yet.
        Tree navTree = (Tree) app.navigator().getControl();
        assertEquals(2, navTree.getItemCount(), "the navigator lists both seeded LOCAL projects");
        assertEquals(0, app.tabFolder().getItemCount(), "no editor tabs before a project is opened");

        // Open the first: one tab, its model materialises, it is the active editor.
        app.openProject(first);
        pumpEvents();
        assertEquals(1, app.tabFolder().getItemCount(), "opening a project adds one tab");
        VellumModelEditorView firstView = app.currentView();
        assertNotNull(firstView, "the active editor is the first project's view");
        Tree firstTree = (Tree) firstView.viewer().getControl();
        assertEquals(1, firstTree.getItemCount(), "the Library root renders in the first editor");

        // Open the second: two tabs, the second becomes active (a distinct editor view).
        app.openProject(second);
        pumpEvents();
        assertEquals(2, app.tabFolder().getItemCount(), "opening a second project adds a second tab");
        VellumModelEditorView secondView = app.currentView();
        assertNotSame(firstView, secondView, "each project has its own editor view");

        // The shared property sheet follows the active editor's selection: select the second Library root.
        Object secondLibrary = ((Tree) secondView.viewer().getControl()).getItem(0).getData();
        secondView.viewer().setSelection(new StructuredSelection(secondLibrary), true);
        pumpEvents();
        assertTrue(app.propertySheet().table().getTable().getItemCount() >= 1,
                "the shared Properties sheet shows the active editor's selected element");

        // Re-opening the first project re-selects its existing tab (no duplicate) and retargets to its view.
        app.openProject(first);
        pumpEvents();
        assertEquals(2, app.tabFolder().getItemCount(), "re-opening an open project does not add a tab");
        assertSame(firstView, app.currentView(), "re-opening re-activates the same editor view");

        // Closing the active editor removes its tab.
        app.closeActiveEditor();
        pumpEvents();
        assertEquals(1, app.tabFolder().getItemCount(), "closing the active editor removes one tab");
        assertSame(secondView, app.currentView(), "the remaining tab becomes active");
    }

    @Test
    void newModelAndSaveAsCreateLocalProjectsAndOpenThem() {
        VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        pumpEvents();

        Tree navTree = (Tree) app.navigator().getControl();
        assertEquals(1, navTree.getItemCount(), "one seeded project to start");

        // New Model: a new LOCAL project with a bare Library root, opened in a tab.
        ProjectSpaceView fresh = app.newModel("Fresh Catalogue");
        pumpEvents();
        assertNotNull(fresh, "New Model creates a LOCAL project");
        assertEquals(2, session.workspace().projects().size(), "the workspace now has two projects");
        assertEquals(2, navTree.getItemCount(), "the navigator refreshes to show the new project");
        assertEquals(1, app.tabFolder().getItemCount(), "the new model opens in a tab");
        Tree freshTree = (Tree) app.currentView().viewer().getControl();
        assertEquals(1, freshTree.getItemCount(), "the new model has its Library root");

        // Edit the new model, then Save As a copy — the copy is a distinct LOCAL project opened in its own tab.
        Object library = freshTree.getItem(0).getData();
        app.currentView().viewer().setSelection(new StructuredSelection(library), true);
        pumpEvents();

        ProjectSpaceView copy = app.saveAsCopy("Fresh Catalogue copy");
        pumpEvents();
        assertNotNull(copy, "Save As creates a copy project");
        assertNotSame(fresh.projectId(), copy.projectId(), "the copy is a distinct project id");
        assertEquals(3, session.workspace().projects().size(), "Save As added a third project");
        assertEquals(3, navTree.getItemCount(), "the navigator shows the copy");
        assertEquals(2, app.tabFolder().getItemCount(), "the copy opens in its own tab");
    }

    @Test
    void folderAndModelManagementRunsOverTheProjectStructure() {
        ProjectSpaceView project = VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        pumpEvents();

        // The seeded project holds one Model node at its root (the seeded library), no folders.
        assertEquals(1, project.list("").size(), "the seeded project has one model at the root");

        // New Folder at the root, then a New Model inside it (a bare Library domain root + a Model node).
        ModelElementId folder = app.createFolder(project, "", "Catalogues");
        assertNotNull(folder, "New Folder returns the folder node id");
        assertEquals(2, project.list("").size(), "the root now holds the seeded model plus the new folder");
        ModelElementId model = app.createModelIn(project, "Catalogues", "Rare Books");
        assertNotNull(model, "New Model returns the model node id");
        assertEquals(1, project.list("Catalogues").size(), "the new model sits inside the folder");

        // The navigator shows the project with its folder + model children (top-level rows are projects).
        Tree navTree = (Tree) app.navigator().getControl();
        assertEquals(1, navTree.getItemCount(), "one project at the navigator root");

        // Open the folder's model in its own tab — the tree is rooted at that model's Library, not the whole project.
        DirNode modelNode = project.list("Catalogues").get(0);
        app.openModel(project, modelNode);
        pumpEvents();
        assertEquals(1, app.tabFolder().getItemCount(), "the folder's model opens in a tab");
        Tree modelTree = (Tree) app.currentView().viewer().getControl();
        assertEquals(1, modelTree.getItemCount(), "the tab is rooted at the model's own Library root");

        // Rename the model node; the open tab's title follows.
        app.renameNode(project, model, "Manuscripts");
        pumpEvents();
        assertEquals("Manuscripts", project.list("Catalogues").get(0).name(), "the model node is renamed");
        assertEquals("Manuscripts", app.tabFolder().getItem(0).getText().replace(" *", ""),
                "the tab title tracks the renamed model");

        // Move the model out of the folder to the root; the folder is left empty.
        app.moveNode(project, model, "");
        assertTrue(project.list("Catalogues").isEmpty(), "the model left the folder");
        assertEquals(3, project.list("").size(), "the seeded model, the folder, and the moved model are at the root");

        // Delete the now-empty folder (REQUIRE_EMPTY), then delete the moved model.
        app.deleteFolderNode(project, folder);
        assertEquals(2, project.list("").size(), "the empty folder is gone");
        app.deleteModelNode(project, model);
        assertEquals(1, project.list("").size(), "only the seeded model remains at the root");
    }

    @Test
    void vellumMenuSharesCommitsAndUpdatesTheActiveProject() {
        session.connect(new InMemoryVellumConnection(session.workspace()));
        ProjectSpaceView project = VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(project);
        pumpEvents();

        // Share promotes the LOCAL project to the server.
        assertFalse(project.state().isOnServer(), "the project starts LOCAL");
        assertTrue(app.shareActive(), "sharing a LOCAL project succeeds against the in-memory server");
        assertTrue(project.state().isOnServer(), "after Share the project is on the server");

        // Edit through the editor's command stack, then Commit pushes the pending operation(s).
        VellumEmfEditingSession editing = app.activeEditing();
        assertNotNull(editing);
        EObject library = (EObject) ((Tree) app.currentView().viewer().getControl()).getItem(0).getData();
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        editing.commandStack().execute(SetCommand.create(editing.editingDomain(), library, name, "The British Library"));
        pumpEvents();
        assertTrue(editing.space().hasPendingOperations(), "the edit is pending before commit");

        VellumConnection.CommitOutcome commit = app.commitActive();
        assertNotNull(commit);
        assertTrue(commit.ok(), "the commit succeeds");
        assertTrue(commit.operations() >= 1, "at least the one edit is committed");
        assertFalse(editing.space().hasPendingOperations(), "commit clears the pending log");

        // Update: single client, so the server has nothing newer.
        VellumConnection.UpdateOutcome update = app.updateActive();
        assertNotNull(update);
        assertTrue(update.upToDate(), "a single-client project is already up to date");
    }

    @Test
    void syncCommitsLocalEditsUnderALockInOneStep() {
        session.connect(new InMemoryVellumConnection(session.workspace()));
        ProjectSpaceView project = VellumShell.seedProject(session.workspace(), metamodel, "p1", "British Library");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(project);
        pumpEvents();
        assertTrue(app.shareActive(), "the project is on the server");

        VellumEmfEditingSession editing = app.activeEditing();
        EObject library = (EObject) ((Tree) app.currentView().viewer().getControl()).getItem(0).getData();
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        editing.commandStack().execute(SetCommand.create(editing.editingDomain(), library, name, "The British Library"));
        pumpEvents();
        assertTrue(editing.space().hasPendingOperations(), "the edit is pending before sync");

        // Pessimistic sync: the locked update-then-commit lands the edit in one atomic step.
        VellumConnection.SyncOutcome outcome = app.syncActive();
        assertNotNull(outcome);
        assertTrue(outcome.ok(), "the locked sync landed");
        assertEquals(VellumConnection.SyncOutcome.Status.SYNCED, outcome.status(), "a single client fast-forwards");
        assertTrue(outcome.committed() >= 1, "the pending edit was committed under the lock");
        assertFalse(editing.space().hasPendingOperations(), "sync cleared the pending log");
    }

    @Test
    void syncIsBlockedWhileAnotherClientHoldsTheProjectLock() {
        InMemoryVellumServer server = new InMemoryVellumServer();
        InMemoryVellumConnection connection = new InMemoryVellumConnection(server, session.workspace());
        session.connect(connection);
        ProjectSpaceView project = VellumShell.seedProject(session.workspace(), metamodel, "lib", "Library");
        assertTrue(connection.share(project));

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(project);
        pumpEvents();

        VellumEmfEditingSession editing = app.activeEditing();
        EObject library = (EObject) ((Tree) app.currentView().viewer().getControl()).getItem(0).getData();
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        editing.commandStack().execute(SetCommand.create(editing.editingDomain(), library, name, "Renamed"));
        pumpEvents();

        // Another client grabs the project's exclusive lock.
        String otherHold = server.acquireLock("lib", "another-client");
        assertNotNull(otherHold, "the other client takes the lock");

        // Sync is refused while the lock is held, and the local edit is left untouched.
        VellumConnection.SyncOutcome blocked = app.syncActive();
        assertEquals(VellumConnection.SyncOutcome.Status.LOCKED, blocked.status(), "sync sees the lock held elsewhere");
        assertTrue(editing.space().hasPendingOperations(), "a blocked sync leaves the edit pending");
        // The same lock blocks an optimistic commit too — that is the pessimistic guarantee.
        assertFalse(app.commitActive().ok(), "a competing commit is rejected while the lock is held");

        // Once the other client releases, the sync lands.
        server.releaseLock("lib", otherHold);
        VellumConnection.SyncOutcome landed = app.syncActive();
        assertTrue(landed.ok(), "sync succeeds once the lock is free");
        assertFalse(editing.space().hasPendingOperations(), "the edit committed under the lock");
        assertNull(server.lockHolder("lib"), "sync released the lock it took");
    }

    @Test
    void syncAbortsOnAHardConflictLeavingTheEditPending() throws Exception {
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        InMemoryVellumServer server = new InMemoryVellumServer();

        // Client A shares "lib" and commits a rename.
        VellumEditorSession sessionA = new VellumEditorSession(new SwtUiExecutor(display),
                Files.createTempDirectory("syncA"));
        InMemoryVellumConnection connectionA = new InMemoryVellumConnection(server, sessionA.workspace());
        ProjectSpaceView projectA = VellumShell.seedProject(sessionA.workspace(), metamodel, "lib", "Library (A)");
        connectionA.share(projectA);
        VellumEmfEditingSession editingA = VellumEmfEditingSession.open(projectA, metamodel);
        editingA.commandStack().execute(
                SetCommand.create(editingA.editingDomain(), editingA.resource().getEObject("lib"), name, "Server Rename"));
        connectionA.commit(projectA, "A");
        editingA.close();

        // Client B (the shell) checks out v0, edits the same attribute, then Sync — a hard conflict.
        InMemoryVellumConnection connectionB = new InMemoryVellumConnection(server, session.workspace());
        session.connect(connectionB);
        ProjectSpaceView projectB = connectionB.checkout("lib", "Library (B)");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(projectB);
        pumpEvents();

        VellumEmfEditingSession editingB = app.activeEditing();
        EObject libraryB = (EObject) ((Tree) app.currentView().viewer().getControl()).getItem(0).getData();
        editingB.commandStack().execute(SetCommand.create(editingB.editingDomain(), libraryB, name, "My Rename"));
        pumpEvents();

        VellumConnection.SyncOutcome outcome = app.syncActive();
        assertEquals(VellumConnection.SyncOutcome.Status.CONFLICT, outcome.status(), "sync aborts, it does not merge");
        assertTrue(editingB.space().hasPendingOperations(), "an aborted sync leaves the local edit pending");
        assertNull(server.lockHolder("lib"), "the sync lock is released on abort");

        sessionA.close();
    }

    @Test
    void updatePullsAnotherClientsCommitIntoTheOpenEditor() throws Exception {
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        InMemoryVellumServer sharedServer = new InMemoryVellumServer();

        // --- Client A: a second workspace/connection over the same server. It shares "lib", edits it, and commits. ---
        VellumEditorSession sessionA = new VellumEditorSession(new SwtUiExecutor(display),
                Files.createTempDirectory("vellum-clientA"));
        InMemoryVellumConnection connectionA = new InMemoryVellumConnection(sharedServer, sessionA.workspace());
        ProjectSpaceView projectA = VellumShell.seedProject(sessionA.workspace(), metamodel, "lib", "Library (A)");
        assertTrue(connectionA.share(projectA), "A shares the project to the server");

        VellumEmfEditingSession editingA = VellumEmfEditingSession.open(projectA, metamodel);
        EObject libraryA = editingA.resource().getEObject("lib");
        editingA.commandStack().execute(SetCommand.create(editingA.editingDomain(), libraryA, name, "Reading Room"));
        VellumConnection.CommitOutcome committed = connectionA.commit(projectA, "A renamed the library");
        assertTrue(committed.ok() && committed.operations() >= 1, "A commits its edit as a new server version");

        // --- Client B: the shell. It connects to the SAME server, checks out "lib", and opens it. ---
        InMemoryVellumConnection connectionB = new InMemoryVellumConnection(sharedServer, session.workspace());
        session.connect(connectionB);
        ProjectSpaceView projectB = connectionB.checkout("lib", "Library (B)");
        assertNotNull(projectB, "B checks out the shared project at v0");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(projectB);
        pumpEvents();

        // B's editor starts at the v0 baseline — it has NOT seen A's rename yet.
        assertEquals("Library (A)", nameOf(app, name), "B opens the checked-out baseline, before A's change");

        // Update pulls A's committed operation and re-materialises B's open editor.
        VellumConnection.UpdateOutcome update = app.updateActive();
        pumpEvents();
        assertNotNull(update);
        assertFalse(update.upToDate(), "there is a newer version on the server");
        assertEquals(1, update.applied(), "A's single operation is pulled");
        assertEquals("Reading Room", nameOf(app, name), "B's open editor now shows A's committed change");

        editingA.close();
        sessionA.close();
    }

    @Test
    void aPeersSelectionDecoratesTheSharedElementAsAlsoHere() throws Exception {
        InMemoryVellumServer server = new InMemoryVellumServer();
        InMemoryPresenceHub hub = new InMemoryPresenceHub(); // one in-process presence bus shared by both clients

        // --- Client A: shares "lib" and is represented only by its presence (announcing needs no shell). ---
        VellumEditorSession sessionA = new VellumEditorSession(new SwtUiExecutor(display),
                Files.createTempDirectory("presenceA"));
        InMemoryVellumConnection connectionA = new InMemoryVellumConnection(server, sessionA.workspace());
        ProjectSpaceView projectA = VellumShell.seedProject(sessionA.workspace(), metamodel, "lib", "Library (A)");
        assertTrue(connectionA.share(projectA), "A shares the project so B can check it out");
        InMemoryVellumPresence presenceA = new InMemoryVellumPresence(hub, "ana");

        // --- Client B: the shell. It checks out "lib", enables presence as "bob", and opens the editor. ---
        InMemoryVellumConnection connectionB = new InMemoryVellumConnection(server, session.workspace());
        session.connect(connectionB);
        session.presence(new InMemoryVellumPresence(hub, "bob"));
        ProjectSpaceView projectB = connectionB.checkout("lib", "Library (B)");

        VellumShell app = new VellumShell(session, metamodel);
        app.createContents(shell);
        shell.open();
        app.openProject(projectB);
        pumpEvents();

        Tree tree = (Tree) app.currentView().viewer().getControl();
        assertFalse(tree.getItem(0).getText().contains("also here"), "no peers on the element yet");

        // A announces presence on the shared Library element ("lib") — B's editor should decorate it.
        presenceA.enter("lib");
        presenceA.here("lib", ModelElementId.fromString("lib"));
        pumpEvents();
        assertTrue(tree.getItem(0).getText().contains("also here: ana"),
                "B's editor marks the element A is on: " + tree.getItem(0).getText());

        // A moves off to a different element — the Library decoration clears (per-element granularity).
        presenceA.here("lib", ModelElementId.fromString("lib-book-1"));
        pumpEvents();
        assertFalse(tree.getItem(0).getText().contains("also here"),
                "the decoration is per-element: it clears when A moves to another element");

        // A leaves the project entirely — no presence remains.
        presenceA.here("lib", ModelElementId.fromString("lib"));
        pumpEvents();
        assertTrue(tree.getItem(0).getText().contains("also here: ana"), "A back on the Library element");
        presenceA.leave("lib");
        pumpEvents();
        assertFalse(tree.getItem(0).getText().contains("also here"), "the decoration clears when A leaves");

        sessionA.close();
    }

    private static String nameOf(VellumShell app, EStructuralFeature name) {
        EObject library = app.activeEditing().resource().getEObject("lib");
        return (String) library.eGet(name);
    }

    @Test
    void conflictingUpdateReturnsAMergeThatKeepsTheirsWhenChosen() throws Exception {
        Conflict conflict = setUpConflict("Server Rename", "My Rename");
        assertNotNull(conflict.merge, "a conflicting update returns a merge to resolve");
        assertFalse(conflict.merge.rows().isEmpty(), "the merge lists the conflict");

        conflict.merge.keepAllTheirs();
        assertTrue(conflict.merge.isComplete(), "every row is resolved");
        conflict.merge.apply();

        assertEquals("Server Rename", mergedName(conflict.space, conflict.name),
                "keeping theirs takes the server's value");
        assertFalse(conflict.space.hasPendingOperations(), "theirs-wins drops the local edit");
    }

    @Test
    void conflictingUpdateReturnsAMergeThatKeepsMineWhenChosen() throws Exception {
        Conflict conflict = setUpConflict("Server Rename", "My Rename");
        assertNotNull(conflict.merge);

        conflict.merge.keepAllMine();
        conflict.merge.apply();

        assertEquals("My Rename", mergedName(conflict.space, conflict.name),
                "keeping mine preserves the local value on top of the pulled base");
        assertTrue(conflict.space.hasPendingOperations(), "mine-wins keeps the local edit pending to commit");
    }

    /** Two clients edit the same Library.name and B updates over its own uncommitted edit — a hard conflict. */
    private Conflict setUpConflict(String aName, String bName) throws Exception {
        EClass libraryClass = (EClass) metamodel.getEClassifier("Library");
        EStructuralFeature name = libraryClass.getEStructuralFeature("name");
        InMemoryVellumServer server = new InMemoryVellumServer();

        VellumEditorSession sessionA = new VellumEditorSession(new SwtUiExecutor(display),
                Files.createTempDirectory("conflictA"));
        InMemoryVellumConnection connectionA = new InMemoryVellumConnection(server, sessionA.workspace());
        ProjectSpaceView projectA = VellumShell.seedProject(sessionA.workspace(), metamodel, "lib", "Library (A)");
        connectionA.share(projectA);
        VellumEmfEditingSession editingA = VellumEmfEditingSession.open(projectA, metamodel);
        editingA.commandStack().execute(
                SetCommand.create(editingA.editingDomain(), editingA.resource().getEObject("lib"), name, aName));
        connectionA.commit(projectA, "A");
        editingA.close();

        VellumEditorSession sessionB = new VellumEditorSession(new SwtUiExecutor(display),
                Files.createTempDirectory("conflictB"));
        InMemoryVellumConnection connectionB = new InMemoryVellumConnection(server, sessionB.workspace());
        ProjectSpaceView projectB = connectionB.checkout("lib", "Library (B)");
        VellumEmfEditingSession editingB = VellumEmfEditingSession.open(projectB, metamodel);
        editingB.commandStack().execute(
                SetCommand.create(editingB.editingDomain(), editingB.resource().getEObject("lib"), name, bName));

        VellumConnection.UpdateOutcome outcome = connectionB.update(projectB);
        return new Conflict(projectB.open(), outcome.conflict(), name);
    }

    private record Conflict(ProjectSpace space, VellumConnection.Merge merge, EStructuralFeature name) { }

    /** Materialise a client's current merged model (base + surviving pending) and read the library name. */
    private String mergedName(ProjectSpace space, EStructuralFeature name) {
        Project display = space.project().copy();
        for (AbstractOperation op : space.pendingOperations()) {
            op.apply(display);
        }
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet(metamodel);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("merged.xmi"));
        mapper.toResource(EmfModelMapper.domainOnly(display), metamodel, resource);
        return (String) resource.getEObject("lib").eGet(name);
    }

    private void pumpEvents() {
        if (display == null || display.isDisposed()) {
            return;
        }
        while (display.readAndDispatch()) {
            // drain
        }
    }
}
