package com.humanfactor.emf.repository.clientkit.emf.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SynchronizationController;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.CommandStackChangeRecorder;
import com.humanfactor.emf.repository.clientkit.emf.NestingAwareCommandStack;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.merge.HeadlessMergePolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureTouch;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.notify.impl.AdapterImpl;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The recorder-suspension discipline, asserted on the wrapper that exists to enforce it.
 *
 * <h2>What can go wrong, and why nothing was watching</h2>
 * With a live write-through EMF model, an {@code update()} / {@code resolve()} / {@code sync()} <em>applies</em> an
 * incoming operation span onto the model. Every applied mutation fires an EMF notification, and a listening
 * {@link NotificationChangeRecorder} re-records those notifications as fresh <em>local</em> edits — so the incoming
 * span echoes into the pending log and the next commit sends it straight back. {@link RecorderManagedController}
 * exists to make the suspend/resume bracket structural rather than remembered; its javadoc calls the manual version
 * "the single most dangerous manual step in the EMF binding".
 *
 * <p>Nothing asserted it. Before this test the class was named by no test in the tree, and the integration tests
 * that do exercise the discipline hand-roll the bracket themselves — {@code RealtimeSyncOverJettyTest:93},
 * {@code EditingDomainSyncOverJettyTest:226}, {@code StreamingCheckoutOverJettyTest:104} and
 * {@code EmfDrivenConvergenceTest:137} all write {@code recorder.suspend(); try { … } finally { recorder.resume(); }}
 * around the apply, bypassing the wrapper. That is the failure mode in {@code testing-the-apparatus.md} §2.16: a
 * refactor performed <em>for</em> safety can leave the tests where they were, still proving the manual discipline the
 * refactor was meant to retire. Deleting {@code suspended(…)} from any verb below would have gone unnoticed.
 *
 * <h2>How it is measured</h2>
 * Not by reading a flag — {@code NotificationChangeRecorder} is final and its {@code suspended} field is private, and
 * a flag is the wrong observable anyway. The endpoint stub instead performs a real EMF mutation <em>while the verb is
 * in flight</em> (from inside {@code getChanges}, which every applying verb calls, and from inside {@code commit}) and
 * samples the pending log at that instant. A mutation that does not reach the log is a mutation the recorder dropped,
 * which is exactly the property the bracket is for.
 */
class RecorderManagedControllerTest {

    private static final LogMessage LOG = new LogMessage("t", Instant.ofEpochSecond(1), "edit");
    private static final HeadlessMergePolicy POLICY = new AbortOnHardConflictPolicy();
    private static final VersionId BASE = VersionId.of("v1");
    private static final VersionId HEAD = VersionId.of("v2");

    private EPackage pkg;
    private EClass nodeClass;
    private EAttribute titleFeature;
    private EAttribute nameFeature;
    private ResourceSet resources;
    private XMIResource resource;
    private ProjectSpace space;
    private ProbeEndpoint endpoint;
    private RecorderManagedController managed;

    @BeforeEach
    void setUp() {
        pkg = metamodel();
        resources = new EmfModelMapper().newResourceSet(pkg);
        resource = (XMIResource) resources.createResource(URI.createURI("live.xmi"));
        space = new ProjectSpace("P", new InMemoryProject(), BASE);
        endpoint = new ProbeEndpoint();
        // The constructor installs the recorder — that is part of what is under test, so it is not installed here.
        managed = new RecorderManagedController(
                new NotificationChangeRecorder(resource), new SynchronizationController(endpoint, space));
    }

    private EPackage metamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage pkg = f.createEPackage();
        pkg.setName("probe");
        pkg.setNsURI("http://example.org/probe");
        pkg.setNsPrefix("probe");
        nodeClass = f.createEClass();
        nodeClass.setName("Node");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        nodeClass.getEStructuralFeatures().add(title);
        titleFeature = title;
        // A second attribute, so "the same element" and "the same feature" stop being the same question — the
        // whole point of feature-level attribution, and untestable on a one-attribute metamodel.
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        nodeClass.getEStructuralFeatures().add(name);
        nameFeature = name;
        // A bidirectional pair and a containment reference: the two shapes where one edit legitimately writes more
        // than the feature it names, and so the two ways feature-level matching could start crying wolf.
        EReference partner = f.createEReference();
        partner.setName("partner");
        partner.setEType(nodeClass);
        EReference partnerOf = f.createEReference();
        partnerOf.setName("partnerOf");
        partnerOf.setEType(nodeClass);
        partner.setEOpposite(partnerOf);
        partnerOf.setEOpposite(partner);
        nodeClass.getEStructuralFeatures().add(partner);
        nodeClass.getEStructuralFeatures().add(partnerOf);
        EReference children = f.createEReference();
        children.setName("children");
        children.setEType(nodeClass);
        children.setContainment(true);
        children.setUpperBound(-1);
        nodeClass.getEStructuralFeatures().add(children);
        pkg.getEClassifiers().add(nodeClass);
        return pkg;
    }

    /** A live EMF mutation of the kind an applied incoming span produces. */
    private void editLiveModel() {
        resource.getContents().add(EcoreUtil.create(nodeClass));
    }

    /**
     * The positive control (§2.2). Every case below reads "the pending log did not grow", and a probe that cannot
     * record anything would satisfy all of them for the wrong reason — a suspension that is really a broken fixture.
     * This pins the probe down: with the wrapper merely constructed, one live edit is one recorded operation, which
     * also asserts that the constructor installed the recorder on the controller's own {@link ProjectSpace}.
     */
    @Test
    void theConstructorInstallsTheRecorderSoAnOrdinaryLiveEditIsCaptured() {
        assertFalse(space.hasPendingOperations(), "nothing recorded before the edit");

        editLiveModel();

        assertEquals(1, space.pendingOperations().size(),
                "the probe used by every case below does reach the log when the recorder is live");
    }

    @Test
    void updateAppliesWithTheRecorderSuspended() {
        managed.update();

        assertEquals(0, endpoint.duringGetChanges,
                "an EMF mutation while update() was applying must not be recorded as a local edit");
        assertFalse(space.hasPendingOperations(), "and it is not in the log afterwards either");
    }

    @Test
    void updateUnderAPolicyAppliesWithTheRecorderSuspended() {
        managed.update(POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void resolveAppliesWithTheRecorderSuspended() {
        managed.resolve(POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void syncAppliesWithTheRecorderSuspended() {
        managed.sync(LOG);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    @Test
    void syncUnderAPolicyAppliesWithTheRecorderSuspended() {
        managed.sync(LOG, POLICY);

        assertEquals(0, endpoint.duringGetChanges);
        assertFalse(space.hasPendingOperations());
    }

    /**
     * The deliberate exception, and the reason the bracket is per-verb rather than around the whole controller: a
     * commit reads the pending log and sends it upward, applying nothing locally, so there is no echo to prevent and
     * suspending would instead <em>drop</em> a concurrent edit.
     */
    @Test
    void commitKeepsTheRecorderLive() {
        editLiveModel(); // something to commit — an empty pending log never reaches the server
        int before = space.pendingOperations().size();

        managed.commit(LOG);

        assertTrue(endpoint.duringCommit > before,
                "a concurrent EMF edit during a commit is a local edit and must be recorded, not dropped; "
                        + "the log held " + before + " operations before the commit and "
                        + endpoint.duringCommit + " during it");
    }

    /**
     * {@code sync}'s internal commit runs suspended, unlike the bare {@link RecorderManagedController#commit}. The
     * asymmetry is deliberate and is pinned here so it is a decision rather than a drift: {@code sync} holds the
     * server lock across update-then-commit as one atomic verb, and a mutation recorded partway through would land
     * in a log that {@code doCommit} is about to clear on success — losing the edit. Suspending the whole span
     * refuses the edit visibly instead of accepting and then discarding it.
     */
    @Test
    void theCommitInsideSyncIsSuspendedTooBecauseSyncIsOneAtomicVerb() {
        editLiveModel();
        int before = space.pendingOperations().size();

        managed.sync(LOG);

        assertEquals(before, endpoint.duringCommit,
                "sync brackets its whole span, so its commit does not record either");
    }

    /**
     * An edit recorded while a commit is in flight survives the commit.
     *
     * <p>The other half of {@link #commitKeepsTheRecorderLive()}, and for a long time the missing half. That test
     * asserts the edit is <em>recorded</em> during the commit, which it was — and then
     * {@code doCommit} called {@code clearPending()}, which cleared the whole log rather than the batch it had
     * just sent, and the edit was gone. Recorded and discarded is indistinguishable from never recorded once the
     * commit returns, so keeping the recorder live achieved exactly nothing without this.
     *
     * <p>The probe endpoint edits the live model from inside {@code commit}, which is the shape the window
     * actually takes: not a second thread, but a reentrant edit — a notification listener, a UI callback — during
     * the round trip.
     */
    @Test
    void anEditRecordedDuringACommitSurvivesIt() {
        editLiveModel(); // one operation to commit
        assertEquals(1, space.pendingOperations().size(), "the fixture did not record the edit to be committed");

        managed.commit(LOG);

        assertEquals(2, endpoint.duringCommit,
                "the probe's edit was not recorded during the commit, so this test is not exercising the window");
        assertEquals(1, space.pendingOperations().size(),
                "the edit made during the commit did not survive it: the commit sent one operation and cleared "
                        + "two, so an edit that was correctly recorded was discarded by the clear that followed");
    }

    /**
     * A nested bracket's inner resume must not un-suspend the outer one.
     *
     * <p>The case a boolean cannot express, and the javadoc used to claim it could: "safe to nest around a single
     * update because {@code resume()} simply clears the flag" — which is backwards. A flag is safe to <em>set</em>
     * twice; clearing it once ends every suspension at once, so an inner bracket returning mid-apply silently
     * re-enabled the recording the outer bracket existed to prevent, and the applied span echoed back into the
     * pending log as fresh local edits.
     *
     * <p>Nesting is not hypothetical here: {@link RecorderManagedController#suspended(Supplier)} is public and
     * documented for "callers that apply an incoming span through a path this wrapper does not name", so a caller
     * bracketing a sequence that itself calls {@code update()} nests two deep by design.
     */
    @Test
    void anInnerBracketDoesNotResumeTheOuterOne() {
        managed.suspended(() -> {
            managed.suspended(() -> "inner");
            // Still inside the outer bracket. With a flag this edit is recorded; with a counter it is not.
            editLiveModel();
            return "outer";
        });

        assertFalse(space.hasPendingOperations(),
                "an edit made after an inner bracket returned but while the outer was still open was recorded — "
                        + "the inner resume ended the outer suspension, which is the whole reason the depth is "
                        + "counted rather than flagged");

        editLiveModel();
        assertEquals(1, space.pendingOperations().size(),
                "and the outermost resume must still restore recording, or the counter never reaches zero");
    }

    /**
     * What suspension discards is counted, so a silent drop becomes a visible one.
     *
     * <p>Not a defect detector, and the assertion is careful to claim only what is sound: most of this count is
     * the applied span being correctly ignored. What it buys is that "nothing was recorded here" and "seventeen
     * operations were thrown away here" stop being the same observation, which is the prerequisite for ever
     * telling an echo apart from a reaction to one.
     */
    @Test
    void operationsDiscardedWhileSuspendedAreCounted() {
        long before = managed.droppedDuringApplies();

        managed.suspended(() -> {
            editLiveModel();
            editLiveModel();
            return null;
        });

        assertFalse(space.hasPendingOperations(), "the suspension did not hold");
        assertEquals(before + 2, managed.droppedDuringApplies(),
                "two operations were dropped by the suspension and the recorder did not count them; a drop that "
                        + "is not counted is indistinguishable from no edit having happened at all");
    }

    /** The per-window observer reports the drop count for that window, which a lifetime total cannot localise. */
    @Test
    void eachApplyWindowReportsWhatItDropped() {
        List<Long> windows = new java.util.ArrayList<>();
        managed.onApplyWindow(windows::add);

        managed.suspended(() -> {
            editLiveModel();
            return null;
        });
        managed.suspended(() -> null); // a window that drops nothing still reports

        assertEquals(List.of(1L, 0L), windows,
                "each apply window must report its own drop count: a cumulative total cannot say which apply was "
                        + "the one that discarded something it should not have");
    }

    /**
     * The command-stack recorder can be bracketed by this wrapper at all — which it could not be.
     *
     * <p>{@code CommandStackChangeRecorder} calls itself "the notification recorder's intended production wiring":
     * it is what an EMF editor deploys. It exposed no suspend, held its inner recorder privately, and this wrapper
     * demanded a {@code NotificationChangeRecorder} — so the recorder most likely to be in production was the one
     * that could not be handed to the class whose entire purpose is to bracket the apply. Nothing failed; the
     * combination simply did not compile, and every integrator quietly used something else or hand-rolled it.
     *
     * <p>The type is the assertion as much as the behaviour: this test would not compile before the SPI carried
     * suspend/resume. The behaviour is asserted too, so that a delegation which forwards to nothing cannot pass.
     */
    @Test
    void theCommandStackRecorderIsBracketableThroughTheSpi() {
        NestingAwareCommandStack commands = new NestingAwareCommandStack();
        ProjectSpace ownSpace = new ProjectSpace("P2", new InMemoryProject(), BASE);
        RecorderManagedController stackManaged = new RecorderManagedController(
                new CommandStackChangeRecorder(resource, commands),
                new SynchronizationController(new ProbeEndpoint(), ownSpace));

        stackManaged.suspended(() -> {
            editLiveModel();
            return null;
        });
        commands.flush(); // a boundary, so anything buffered would reach the pending log

        assertFalse(ownSpace.hasPendingOperations(),
                "an edit applied inside the bracket reached the pending log, so the command-stack recorder's "
                        + "suspend does not reach the notification recorder it wraps");
        assertEquals(1, stackManaged.droppedDuringApplies(),
                "the drop was not counted through the delegation, so the accounting stops at the wrapper");
    }

    @Test
    void suspendedResumesTheRecorderEvenWhenTheOperationThrows() {
        assertThrows(IllegalStateException.class, () -> managed.suspended(() -> {
            throw new IllegalStateException("the apply blew up");
        }));

        editLiveModel();

        assertEquals(1, space.pendingOperations().size(),
                "a throwing apply must not leave the recorder deaf for the rest of the session");
    }

    // ---- attribution: telling the applied span apart from a reaction to it ------------------------------------

    /**
     * The healthy case, and the one that must stay quiet: an apply whose every drop is the span itself.
     *
     * <p>This is the control for the two tests after it (§2.2), and it carries more weight than a control usually
     * does, because a detector's failure mode is not silence but noise. Element-level reconciliation on an ordinary
     * update sees the whole applied span come back through the recorder's drop sink — that is what suspension is
     * <em>for</em> — and any change that made those drops fail to match would turn every update into a report of a
     * bug that is not there. A detector that fires on the healthy path is worse than none: it gets switched off,
     * and takes the real reports with it.
     *
     * <p>Write-through on purpose. The applied operation lands on the same {@link XMIResource} the recorder
     * observes, so the notification is real and the drop is real; a fixture whose project is a detached
     * {@code InMemoryProject} would drop nothing and pass for want of anything to reconcile.
     */
    @Test
    void anApplyWhoseDropsAreAllItsOwnSpanReportsNothing() {
        LiveFixture fixture = liveFixture("healthy", 1);
        fixture.endpoint.span = List.of(new AttributeOperation(fixture.id(0), "title", null, "from-server"));

        fixture.managed.update();

        assertTrue(fixture.drops() > 0,
                "the applied span fired no notification, so this fixture is not write-through and the case below "
                        + "would pass without reconciling anything");
        assertEquals(List.of(), fixture.unattributed,
                "an ordinary update reported a reaction that did not happen: every operation dropped in that "
                        + "window was the applied span itself, and a detector that flags the healthy path is one "
                        + "that gets turned off");
        assertEquals(0, fixture.managed.unattributedDrops());
    }

    /**
     * A mutation made <em>in reaction to</em> the apply is reported — the EMFStore failure, caught.
     *
     * <p>The shape is the known one: an adapter on the model responds to a notification by mutating the model.
     * EMFStore's is an {@code ItemProvider} maintaining a derived feature from {@code notifyChanged}. Here it is one
     * adapter writing a second element's title when the first element's changes, which is the same thing with the
     * ceremony removed.
     *
     * <p>What makes it dangerous is that it is <b>silent</b>: the recorder is suspended for the apply, so the
     * reaction's edit is discarded on its way to the pending log. The model now holds a change no commit will ever
     * carry, and the next checkout of that project does not have it. Nothing throws, nothing logs, and the working
     * copy looks correct locally — the divergence appears on a different machine.
     *
     * <p>The report is what closes that: the operation is still lost (a bracket cannot both suspend and not), but
     * the developer is told which element was written and can move the edit above the model layer, where it
     * belongs.
     */
    @Test
    void anEditMadeInReactionToTheApplyIsReportedAsUnattributed() {
        LiveFixture fixture = liveFixture("reacting", 2);
        fixture.reactTo(0, 1); // the ItemProvider that writes back from notifyChanged
        fixture.endpoint.span = List.of(new AttributeOperation(fixture.id(0), "title", null, "from-server"));

        fixture.managed.update();

        assertEquals(1, fixture.unattributed.size(),
                "the reaction was not reported: an adapter mutated an element the incoming span never mentioned, "
                        + "the recorder discarded that edit because it was suspended for the apply, and the "
                        + "developer was told nothing");
        List<AbstractOperation> reported = fixture.unattributed.get(0);
        assertEquals(1, reported.size(), "the span's own operations were reported alongside the reaction");
        assertEquals(Set.of(fixture.id(1)), reported.get(0).involvedModelElements(),
                "the report named the wrong element: it must name what the reaction touched, which is the only "
                        + "thing that points a developer at the listener responsible");
    }

    /**
     * A window nobody announced a span for is counted, not reported.
     *
     * <p>{@link RecorderManagedController#suspended(Supplier)} is public and does not promise to apply anything, so
     * a hand-suspended window has no expectation to reconcile against. Flagging every drop in it would be loud and
     * wrong — the caller suspended deliberately and knows what it was doing — and reporting nothing while looking
     * identical to a clean window would be worse, because "the detector found nothing" and "the detector never
     * looked" are the two answers a reader most needs to tell apart.
     */
    @Test
    void aHandSuspendedWindowWithNoAnnouncedSpanIsCountedRatherThanReported() {
        List<List<AbstractOperation>> reports = new java.util.ArrayList<>();
        managed.onUnattributed(reports::add);

        managed.suspended(() -> {
            editLiveModel();
            return null;
        });

        assertEquals(List.of(), reports,
                "a window that announced no span was reconciled against an empty expectation, so everything it "
                        + "dropped was reported as a reaction — including the work the caller suspended for");
        assertEquals(1, managed.unannouncedWindows(),
                "and it was not counted either, so a wrapper whose verbs are all bypassed is indistinguishable "
                        + "from one that reconciled every window cleanly");
        assertEquals(0, managed.unattributedDrops());
    }

    /**
     * A reaction writing <b>another feature of the very element the span wrote</b> is reported — the blind spot.
     *
     * <p>This is the case element-level attribution could not see, and it is not an exotic one: it is the most
     * natural shape the anti-pattern takes. An {@code ItemProvider} that maintains a derived {@code name} from
     * {@code title} reacts to the span's write by writing the same object. Under element matching the reaction and
     * the span's own echo were the same observation — both "an operation on X" — so the reaction was silently
     * attributed to the apply and lost with it. Feature matching separates them: the span announced
     * {@code X/title} and the recorder dropped {@code X/name}, and nothing accounts for the second.
     *
     * <p>The assertion names the feature rather than only counting, because a detector that fires here for some
     * other reason — an extra echo, a mis-keyed touch — would satisfy a count and prove nothing.
     */
    @Test
    void aReactionWritingAnotherFeatureOfTheSameElementIsReported() {
        LiveFixture fixture = liveFixture("blind-spot", 1);
        fixture.reactTo(0, 0, nameFeature); // notifyChanged on X writes X.name — same element, different feature
        fixture.endpoint.span = List.of(new AttributeOperation(fixture.id(0), "title", null, "from-server"));

        fixture.managed.update();

        assertEquals(1, fixture.unattributed.size(),
                "a reaction that wrote a different feature of the element the span wrote was not reported: "
                        + "element-level matching cannot separate it from the span's own echo, which is exactly "
                        + "the gap feature-level matching exists to close");
        AttributeOperation reported = (AttributeOperation) fixture.unattributed.get(0).get(0);
        assertEquals("name", reported.featureName(),
                "the report named the wrong feature — it must name what the reaction wrote, not what the span did");
        assertEquals(fixture.id(0), reported.modelElementId(),
                "the report named the wrong element");
    }

    /**
     * A bidirectional reference edit reports nothing, though it writes two elements and is recorded twice.
     *
     * <p>The first control on the narrowing, and the one that nearly broke it. Setting {@code A.partner = B} makes
     * EMF notify <em>both</em> ends, so one edit arrives as two operations — {@code A/partner} and its mirror
     * {@code B/partnerOf} — and each of them holds the other's owner among the elements it writes. Had the far end
     * been reported as an unnamed "somewhere in that element", the mirror's write to {@code A} would have been
     * unaccountable against a span that named {@code A/partner} precisely, and the two halves of a single legitimate
     * edit would have accused each other on every reference update in the system.
     *
     * <p>They do not, because a bidirectional operation names the opposite feature it writes. That is what this
     * pins: not that references work, but that the finer matching did not turn them into a false alarm.
     */
    @Test
    void aBidirectionalReferenceEditIsFullyAccountedForOnBothEnds() {
        LiveFixture fixture = liveFixture("bidirectional", 2);
        fixture.endpoint.span = List.of(new SingleReferenceOperation(
                fixture.id(0), "partner", true, "partnerOf", null, fixture.id(1)));

        fixture.managed.update();

        assertTrue(fixture.drops() >= 2,
                "a bidirectional set recorded fewer than two operations, so EMF did not notify both ends here and "
                        + "this control is not exercising the case it exists for");
        assertEquals(List.of(), fixture.unattributed,
                "a plain bidirectional reference update reported itself as a reaction: the far end of a link is "
                        + "written by the opposite feature, and if an operation will not name it the two halves of "
                        + "one edit each look like an unexplained write to the other's element");
        assertEquals(fixture.node(1), fixture.node(0).eGet(fixture.node(0).eClass().getEStructuralFeature("partner")),
                "the span did not actually apply, so nothing was reconciled");
    }

    /**
     * A containment add reports nothing, though it creates an element the span's reference op never named.
     *
     * <p>The second control. Adding a child to a containment reference both creates the child and links it, and is
     * recorded as two operations: a create carrying the whole element, and the reference edit. The create writes an
     * element wholesale and can name no feature of it — the honest wildcard — and the span carries that same create,
     * so the wildcard is on both sides and matches. A narrowing that made whole-element writes unmatchable would
     * break every containment update, which is most of what an EMF model does.
     */
    @Test
    void aContainmentAddIsAccountedForByTheCreateThatAccompaniesIt() {
        LiveFixture fixture = liveFixture("containment", 1);
        ModelElementId child = ModelElementId.create();
        fixture.endpoint.span = List.of(
                new CreateDeleteOperation(ModelElement.create(child, "Node"), false),
                new MultiReferenceOperation(fixture.id(0), "children", false, null, true, 0, List.of(child)));

        fixture.managed.update();

        assertTrue(fixture.drops() > 0, "the containment span applied nothing, so nothing was reconciled");
        assertEquals(List.of(), fixture.unattributed,
                "an ordinary containment add reported itself: the created element is written as a whole and named "
                        + "by no feature, so the create's wildcard is what has to account for it");
    }

    /**
     * A create carrying attributes reports nothing, though it is observed as a create <em>and</em> an attribute set.
     *
     * <p>The third control, and the one that gives {@link FeatureTouch#covers} its asymmetry a reason to exist.
     * Applying a create attaches the element and then writes each attribute it carries, so one announced operation
     * is observed as two: the create itself, which names no feature, and an attribute set, which names one. The
     * expectation is a whole-element wildcard and the observation is precise, so the match only works in that
     * direction — an expectation of "all of X" accounts for an observation of "X's title", while the reverse must
     * not hold or a span that wrote one feature would excuse a reaction that deleted the element.
     *
     * <p>The containment control above cannot show this: there both sides are wildcards, so it passes under strict
     * equality too. This one does not, which is why it is a separate test rather than an extra assertion there.
     */
    @Test
    void aCreateCarryingAttributesAccountsForTheAttributeWritesItCauses() {
        LiveFixture fixture = liveFixture("seeded-create", 1);
        ModelElementId seeded = ModelElementId.create();
        ModelElement element = ModelElement.create(seeded, "Node");
        element.setAttribute("title", "seeded");
        fixture.endpoint.span = List.of(new CreateDeleteOperation(element, false));

        fixture.managed.update();

        assertTrue(fixture.drops() >= 2,
                "the create was observed as fewer than two operations, so it did not write the attribute here and "
                        + "this control is not exercising the wildcard's reach");
        assertEquals(List.of(), fixture.unattributed,
                "a create that carries attributes reported the attributes it wrote as reactions: an operation that "
                        + "writes an element wholesale accounts for the feature writes that creating it causes, or "
                        + "every seeded element in an incoming span is a false alarm");
    }

    // ---- revert ------------------------------------------------------------------------------------------------

    /**
     * {@code revert} unwinds the working copy without the undo being recorded as fresh local edits.
     *
     * <p>The verb of this shape that was not on the wrapper. {@link ProjectSpace#revert()} applies the
     * <em>reverses</em> of the pending log onto the project, and on a write-through model that is a real EMF
     * mutation per operation — so with the recorder live, every undo is recorded as a fresh local edit on its way
     * through.
     *
     * <p><b>What that costs is not what it first looks like</b>, and the difference is worth stating because the
     * obvious assertion is a false one. It is tempting to say the recordings survive the revert and leave a pending
     * log describing the undo — they do not: {@code revert()} clears the log <em>after</em> unwinding, so the
     * recorded reverses are wiped along with the originals and the log ends empty either way. Asserting on the log
     * would pass with the bracket removed.
     *
     * <p>What is actually observable is the recording itself. Each recorded reverse fires
     * {@link ProjectSpace#addChangeListener}, so every observer of the space — a dirty-state indicator, a view
     * refresh, a server-hosted session pushing "model advanced" to its client — is told the user has just made N
     * local edits, during a verb whose entire purpose is that the user now has none. The same operations are
     * appended to the durable pending log before it is cleared, so a crash mid-revert recovers a log holding an
     * operation together with its own reverse. This asserts the listener, which is the deterministic half.
     *
     * <p>Write-through matters here as it does above: against a detached project the reverses fire no EMF
     * notifications at all, nothing is recorded, and an unbracketed revert would pass.
     */
    @Test
    void revertUnwindsTheWorkingCopyWithoutRecordingTheUndo() {
        LiveFixture fixture = liveFixture("revert", 1);
        fixture.node(0).eSet(titleFeature, "local"); // an uncommitted local edit, recorded live
        assertEquals(1, fixture.space.pendingOperations().size(), "the fixture recorded nothing to revert");
        List<Integer> announcedToObservers = new java.util.ArrayList<>();
        fixture.space.addChangeListener(() -> announcedToObservers.add(fixture.space.pendingOperations().size()));

        fixture.managed.revert();

        assertEquals(List.of(), announcedToObservers,
                "the undo was recorded as a fresh local edit: every observer of this space was told the user made "
                        + "a local change while a revert was discarding all of them, and the same operation went "
                        + "into the durable log before revert cleared it");
        assertEquals(null, fixture.node(0).eGet(titleFeature),
                "the revert did not actually unwind the write-through model, so the bracket had nothing to be "
                        + "bracketing and this test proves nothing about it");
        assertFalse(fixture.space.hasPendingOperations(), "the revert left the pending log behind");
        assertEquals(List.of(), fixture.unattributed,
                "the reverses of the pending log are exactly what a revert window expects, so none of them is a "
                        + "reaction; announcing the wrong expectation makes every revert report itself");
        assertTrue(fixture.drops() > 0, "no drop was observed, so the bracket had nothing to prove");
    }

    // ---- the write-through fixture ------------------------------------------------------------------------------

    /**
     * A project that <em>is</em> the observed resource, so an apply fires real notifications.
     *
     * <p>The seeding order is the load-bearing part and it is the production order:
     * {@code EmfWorkspaceProject.build} populates the resource from the checkout, then constructs the
     * {@link EmfProject} over it, then installs the recorder. {@code EmfProject} indexes the elements it can see at
     * construction, so a node added afterwards through raw EMF is not one the project resolves — an operation naming
     * it applies as a no-op by the robustness contract, fires nothing, and the whole fixture goes quiet without
     * failing. Both attribution tests are unfalsifiable in that state, which is how this was found.
     */
    private LiveFixture liveFixture(String name, int nodes) {
        return new LiveFixture(name, nodes);
    }

    private final class LiveFixture {
        final XMIResource live;
        final ProjectSpace space;
        final ReactingEndpoint endpoint = new ReactingEndpoint();
        final RecorderManagedController managed;
        final List<List<AbstractOperation>> unattributed = new java.util.ArrayList<>();
        private final List<ModelElementId> ids = new java.util.ArrayList<>();

        LiveFixture(String name, int nodes) {
            live = (XMIResource) resources.createResource(URI.createURI(name + ".xmi"));
            for (int i = 0; i < nodes; i++) {
                live.getContents().add(EcoreUtil.create(nodeClass)); // the "checkout", before anything observes it
            }
            EmfProject project = new EmfProject(live, pkg);
            project.elementIds().forEach(ids::add); // insertion-ordered, so ids.get(i) is getContents().get(i)
            space = new ProjectSpace(name, project, BASE);
            managed = new RecorderManagedController(
                    new NotificationChangeRecorder(live), new SynchronizationController(endpoint, space))
                    .onUnattributed(unattributed::add);
            // The drop sink is not re-registered here: onDropped replaces rather than chains, so a second
            // registration would quietly displace the wrapper's own reconciliation and leave these tests asserting
            // over a detector that was never wired. The lifetime count is enough to prove a window had drops.
        }

        ModelElementId id(int index) {
            return ids.get(index);
        }

        EObject node(int index) {
            return live.getContents().get(index);
        }

        /** Installs the anti-pattern: an adapter that writes {@code target} whenever {@code source} changes. */
        void reactTo(int source, int target) {
            reactTo(source, target, titleFeature);
        }

        /**
         * The same, writing a nominated feature — so a reaction can be aimed at the element the span itself wrote,
         * which is the case element-level matching could not see.
         */
        void reactTo(int source, int target, EAttribute written) {
            EObject targetNode = node(target);
            node(source).eAdapters().add(new AdapterImpl() {
                private boolean reacting;

                @Override
                public void notifyChanged(Notification msg) {
                    if (reacting || msg.isTouch()) {
                        return;
                    }
                    reacting = true;
                    try {
                        targetNode.eSet(written, "derived"); // the mutation-from-notify that gets lost
                    } finally {
                        reacting = false;
                    }
                }
            });
        }

        /** Operations the recorder discarded over this fixture's life — evidence a window had drops at all. */
        long drops() {
            return managed.droppedDuringApplies();
        }
    }

    /** An endpoint that serves one configurable incoming span and no locks worth the name. */
    private static final class ReactingEndpoint implements RepositoryEndpoint {

        List<AbstractOperation> span = List.of();

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            return new Version(VersionId.of("v3"), branch, 3, expectedBase, null, changePackage, null);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return HEAD;
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            return span;
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            return new LockToken(projectId, owner, Long.MAX_VALUE, 1L);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no lock server behind this stub
        }
    }

    /**
     * An endpoint that mutates the live EMF model from inside the two calls that bracket the interesting windows,
     * and reports how large the pending log was at each of those instants.
     */
    private final class ProbeEndpoint implements RepositoryEndpoint {

        /** Pending-log size sampled just after a live EMF edit made while an applying verb was in flight. */
        int duringGetChanges = -1;

        /** The same, sampled from inside the commit RPC. */
        int duringCommit = -1;

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase,
                              ChangePackage changePackage, LogMessage log, String owner) {
            editLiveModel();
            duringCommit = space.pendingOperations().size();
            return new Version(VersionId.of("v3"), branch, 3, expectedBase, null, changePackage, null);
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            return HEAD; // ahead of BASE, so the applying verbs take their applying path
        }

        @Override
        public List<AbstractOperation> getChanges(String projectId, VersionId from, VersionId to) {
            editLiveModel();
            duringGetChanges = space.pendingOperations().size();
            return List.of();
        }

        @Override
        public LockToken acquireLock(String projectId, String owner) {
            return new LockToken(projectId, owner, Long.MAX_VALUE, 1L);
        }

        @Override
        public void releaseLock(String projectId, LockToken token) {
            // no lock server behind this stub
        }
    }
}
