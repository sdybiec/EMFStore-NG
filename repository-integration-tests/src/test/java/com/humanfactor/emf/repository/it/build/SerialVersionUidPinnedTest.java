package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/**
 * Every serializable class in every module declares its own {@code serialVersionUID}.
 *
 * <h2>What goes wrong without this, which is not the failure anyone expects</h2>
 * A {@link Serializable} class that declares no {@code serialVersionUID} does not thereby have none — the JVM
 * computes one, by hashing the class's <b>own member signatures</b>: its fields, its constructors, and <em>its
 * methods</em>. The identity such a class presents on the wire is therefore a function of its API surface, and
 * adding a method to it silently changes what it claims to be. Every stream written by the old shape then fails to
 * decode against the new one, with an {@code InvalidClassException} naming two numbers and nothing about the cause.
 *
 * <p>Not hypothetical, and this test is not preventive. {@code FeatureOperation}, {@code ReferenceOperation} and
 * {@code CreateDeleteOperation} were each one method short of it, and adding a single accessor to the operation
 * taxonomy broke {@code BinaryVersionCodecTest}'s legacy golden blob. The operation graph is serialized into version
 * snapshots and the durable pending log, so what was at stake was every project's stored history — and the warning
 * arrived from a module three away from the edit.
 *
 * <h2>How the scope got here, which is the part worth reading</h2>
 * It started in {@code repository-core} and was too narrow — the sweep's other findings were in three other modules.
 * Widening it to this module made it a scan of <em>the dependency closure of this module's test classpath</em>,
 * because it worked by loading classes reflectively. That is a coverage rule nobody chose: it left samples, a CLI
 * and an SWT editor out, defended on the grounds that depending on the editor would drag SWT's platform natives onto
 * the classpath. The cost was real, and it was being paid to answer a question that never needed the class loaded.
 *
 * <p>So the scan reads {@code .class} files as bytes ({@link ClassFile}). Compiled output is just files on disk, so
 * coverage is now every module that compiles anything — the RCP bundles and the samples included — with no
 * dependency on any of them and no exclusion list at all. That widening promptly found two of the old exclusion
 * reasons to be simply false: {@code vellum-engine-proto} and {@code vellum-engine-web} were dismissed as "J2CL,
 * transpiled to JavaScript" and both emit ordinary JVM bytecode.
 *
 * <h2>Deciding inheritance, and what is left undecided</h2>
 * Serializability is inherited, so the scan resolves supertypes: ones defined in this tree from the scan itself,
 * ones outside it reflectively. A class whose ancestry runs into a base neither route can see is <b>undecided</b> —
 * not clean. 126 classes in the RCP bundles are in that position, behind 50 Eclipse-platform bases that Tycho
 * supplies from p2 rather than Maven; {@link #everyUnresolvableSupertypeIsAcknowledged()} pins that set by name so
 * the residue stays bounded and a new framework under a class in this tree forces a decision.
 *
 * <p>Both ways of getting this wrong are quiet, and both happened while writing it. A prototype collapsed "cannot
 * tell" into "no" — an unresolved supertype came back null, null is falsy — and declared a clean tree while
 * treating everything below {@code RuntimeException} and {@code AbstractList} as non-serializable. Then the scan
 * resolved lazily, so reading the unresolved-root set before asking for a verdict returned an empty map that reads
 * exactly like success. A clean tree, a broken scan, and a scan that has not run yet must not produce the same
 * output; hence {@link SerializableScan.Verdict} has three values, the third is asserted on, and the scan
 * classifies eagerly.
 *
 * <h2>Watched failing, 2026-09-07</h2>
 * Three injections, because this test now makes three separable claims and a guard nobody has watched fail is a
 * claim rather than evidence.
 * <ul>
 *   <li><b>Coverage.</b> Deleting the pin from {@code VellumCli} in {@code repository-clientkit-cli} — a module the
 *       previous, classpath-bound version of this guard <em>excluded</em> — failed
 *       {@link #everySerializableClassPinsItsIdentity()}. That is the widening paying for itself rather than merely
 *       scanning more.</li>
 *   <li><b>Blindness.</b> Making {@link ClassFile#read} reject every file failed both
 *       {@link #theScanReachesEveryModuleThatCompiledAnything()} and
 *       {@link #everyUnresolvableSupertypeIsAcknowledged()} — a scan that sees nothing cannot report clean.</li>
 *   <li><b>The third verdict.</b> Collapsing {@code UNKNOWN} into {@code NO}, which is the prototype's original
 *       bug, failed {@link #everyUnresolvableSupertypeIsAcknowledged()} as fifty acknowledged bases suddenly
 *       "resolved".</li>
 * </ul>
 *
 * <p><b>Deliberately not a row in {@code falsification-manifest.tsv}.</b> That file's rule is that a row earns its
 * seconds when a test could stop catching its defect <em>silently</em>, and the silent-failure mode here — a scan
 * that reaches nothing — is what the sibling assertions already check from inside, on every build. A row would buy
 * periodic reassurance about assertions that name their defects literally, for about fifteen seconds of every full
 * replay forever. The evidence is recorded here instead, which is the trade that file asks callers to make.
 *
 * <p>Records and enums are exempt because the language already fixes their identity. Anonymous classes are exempt
 * too, and that one is a genuine limitation rather than a tidy-up — {@link #anonymousClassesAreSkippedKnowingly()}
 * holds the count visible instead of implied.
 */
class SerialVersionUidPinnedTest {

    /**
     * Supertypes that cannot be resolved here, leaving their descendants undecided rather than clean.
     *
     * <p>Every one comes from the Eclipse target platform — workbench, JFace, SWT, Equinox, SWTBot, and EMF's UI
     * layer. The RCP bundles are built by Tycho against p2, so those bases are not Maven artifacts and are not on
     * any classpath this module could reasonably assemble; putting an Eclipse target platform here to decide the
     * serializability of a wizard page would be a large cost for classes that never meet an
     * {@code ObjectOutputStream}. EMF's own core resolves — it is an ordinary Maven dependency — which is why
     * {@code EObject} and {@code ItemProviderAdapter} are absent from this list and their descendants are decided.
     *
     * <p>What the list buys is that the residue is <b>named and bounded</b> rather than waved through. It replaced
     * a list of excluded <em>modules</em>, which was far worse: excluding a module skipped its resolvable classes
     * too. A new base arriving here is a new framework under a class in this tree, and somebody gets to decide
     * whether it matters; an entry that disappears means the base became resolvable and the entry is dead weight.
     * Both directions are asserted.
     */
    private static final Set<String> ACKNOWLEDGED_UNRESOLVABLE = new TreeSet<>(List.of(
            // Eclipse workbench
            "org.eclipse.ui.AbstractSourceProvider",
            "org.eclipse.ui.IEditorInput",
            "org.eclipse.ui.INewWizard",
            "org.eclipse.ui.IPartListener",
            "org.eclipse.ui.IPartListener2",
            "org.eclipse.ui.IPerspectiveFactory",
            "org.eclipse.ui.IStartup",
            "org.eclipse.ui.IWorkbenchPreferencePage",
            "org.eclipse.ui.actions.WorkspaceModifyOperation",
            "org.eclipse.ui.application.ActionBarAdvisor",
            "org.eclipse.ui.application.WorkbenchAdvisor",
            "org.eclipse.ui.application.WorkbenchWindowAdvisor",
            "org.eclipse.ui.dialogs.WizardNewFileCreationPage",
            "org.eclipse.ui.ide.IGotoMarker",
            "org.eclipse.ui.part.EditorPart",
            "org.eclipse.ui.part.MultiPageEditorPart",
            "org.eclipse.ui.part.ViewPart",
            "org.eclipse.ui.views.contentoutline.ContentOutlinePage",
            // JFace
            "org.eclipse.jface.action.Action",
            "org.eclipse.jface.action.ContributionItem",
            "org.eclipse.jface.action.IMenuListener",
            "org.eclipse.jface.dialogs.Dialog",
            "org.eclipse.jface.dialogs.TitleAreaDialog",
            "org.eclipse.jface.preference.FieldEditorPreferencePage",
            "org.eclipse.jface.preference.PreferencePage",
            "org.eclipse.jface.viewers.ColumnLabelProvider",
            "org.eclipse.jface.viewers.ILazyTreeContentProvider",
            "org.eclipse.jface.viewers.ISelectionChangedListener",
            "org.eclipse.jface.viewers.ISelectionProvider",
            "org.eclipse.jface.viewers.ITreeContentProvider",
            "org.eclipse.jface.viewers.ITreeViewerListener",
            "org.eclipse.jface.viewers.LabelProvider",
            "org.eclipse.jface.wizard.Wizard",
            "org.eclipse.jface.wizard.WizardPage",
            // EMF's UI layer (edit.ui / common.ui), which the target platform supplies rather than Maven
            "org.eclipse.emf.common.EMFPlugin$EclipsePlugin",
            "org.eclipse.emf.common.ui.EclipseUIPlugin",
            "org.eclipse.emf.common.ui.ViewerPane",
            "org.eclipse.emf.common.ui.viewer.IViewerProvider",
            "org.eclipse.emf.edit.ui.action.EditingDomainActionBarContributor",
            "org.eclipse.emf.edit.ui.provider.AdapterFactoryContentProvider",
            "org.eclipse.emf.edit.ui.view.ExtendedPropertySheetPage",
            // Eclipse core runtime and resources
            "org.eclipse.core.commands.AbstractHandler",
            "org.eclipse.core.expressions.PropertyTester",
            "org.eclipse.core.resources.IResourceChangeListener",
            "org.eclipse.core.resources.IResourceDeltaVisitor",
            "org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer",
            // SWT
            "org.eclipse.swt.events.ControlAdapter",
            "org.eclipse.swt.events.ModifyListener",
            // SWTBot, the RCP UI test harness
            "org.eclipse.swtbot.swt.finder.waits.DefaultCondition",
            // Equinox
            "org.eclipse.equinox.app.IApplication"));

    @Test
    void everySerializableClassPinsItsIdentity() throws Exception {
        Map<String, List<String>> unpinned = scan().unpinned();

        assertEquals(Map.of(), unpinned, """

                These serializable classes declare no serialVersionUID, so the identity each presents on the wire \
                is a hash of its own member signatures — and the next method added to any of them silently \
                invalidates every stream already written from it. In this tree that reaches stored project \
                history: the operation graph is persisted into version snapshots and the durable pending log.

                Do NOT fix this by writing `private static final long serialVersionUID = 1L;`. On a class that has \
                already been persisted, an invented value renames it exactly as adding a method would, and throws \
                away the history this is protecting. Recover the value the JVM has been computing and pin THAT:

                    git worktree add /tmp/pre HEAD
                    mvn -o -f /tmp/pre/pom.xml -pl <module> -am -DskipTests compile
                    # then, against /tmp/pre/<module>/target/classes:
                    ObjectStreamClass.lookupAny(TheClass.class).getSerialVersionUID()

                A brand-new class that has never been serialized anywhere is the one case where any value will do, \
                and 1L is the convention for it.""");
    }

    /**
     * Every module that compiled anything is scanned — there is no exclusion list to fall out of.
     *
     * <p>The floor is what separates a clean tree from a scan that reached nothing: a moved output directory or a
     * parser that quietly returns null would otherwise pass {@link #everySerializableClassPinsItsIdentity()}
     * forever and report the same clean bill of health.
     */
    @Test
    void theScanReachesEveryModuleThatCompiledAnything() throws Exception {
        List<Path> modules = SerializableScan.modulesWithClasses(repoRoot());
        SerializableScan scan = scan();

        assertTrue(modules.size() >= 25,
                "only " + modules.size() + " modules have compiled output; this reactor has far more, so the scan "
                        + "is looking in the wrong place and its clean result means nothing");
        assertTrue(scan.classCount() > 1000,
                "the scan parsed only " + scan.classCount() + " classes, which is too few to be this tree — the "
                        + "class-file parser is rejecting files it should be reading");
        assertTrue(scan.serializableIn("repository-core") > 20,
                "the scan found " + scan.serializableIn("repository-core") + " serializable classes in "
                        + "repository-core, which holds the whole durable graph — it is not resolving inheritance");
    }

    /**
     * The bases this scan cannot resolve are exactly the ones already reviewed.
     *
     * <p>Serializability is inherited, so a class whose ancestry runs into a base neither the scan nor reflection
     * can see is <b>undecided</b> — not clean. 126 classes in the RCP bundles are in that position, behind the 50
     * Eclipse-platform bases listed above, and this holds that set fixed in both directions.
     *
     * <p>I very nearly deleted this test on a misreading. An earlier version of the scan resolved lazily, so a
     * caller that asked for the unresolved roots before asking for any verdict got an empty map — which reads
     * exactly like "everything resolved" and did. The list was removed as stale before the undecided-class count
     * contradicted it, and {@code SerializableScan} now classifies eagerly in its constructor for that reason. A
     * scan that has not looked yet and a scan that found nothing must not be able to give the same answer.
     */
    @Test
    void everyUnresolvableSupertypeIsAcknowledged() throws Exception {
        TreeSet<String> found = new TreeSet<>(scan().unresolvedRoots().keySet());

        TreeSet<String> unexpected = new TreeSet<>(found);
        unexpected.removeAll(ACKNOWLEDGED_UNRESOLVABLE);
        assertEquals(new TreeSet<String>(), unexpected, """

                These supertypes could not be resolved, so every class below them is undecided rather than clean. \
                Either put the artifact defining them on this module's test classpath so their descendants can be \
                decided, or add them to ACKNOWLEDGED_UNRESOLVABLE with the reason they cannot be.""");

        TreeSet<String> stale = new TreeSet<>(ACKNOWLEDGED_UNRESOLVABLE);
        stale.removeAll(found);
        assertEquals(new TreeSet<String>(), stale,
                "these supertypes are acknowledged as unresolvable but the scan resolved them (or nothing extends "
                        + "them any more), so the acknowledgement is dead weight and should be deleted");
    }

    /**
     * Anonymous classes are skipped, and how many is stated rather than implied.
     *
     * <p>The exemption is not free: an anonymous {@code Serializable} subclass can be persisted and cannot
     * practically declare a pinned value, so this is a hole in the coverage. Naming its size is the honest way to
     * carry a limitation that cannot be closed — and if the count moves sharply, somebody should look at why.
     */
    @Test
    void anonymousClassesAreSkippedKnowingly() throws Exception {
        long skipped = scan().anonymousSkipped();

        assertTrue(skipped < 400,
                "the scan is skipping " + skipped + " anonymous classes, far more than this tree had when the "
                        + "exemption was measured — a hole that size deserves a look rather than a default");
    }

    private static SerializableScan scan() throws IOException {
        Path root = repoRoot();
        return new SerializableScan(root, SerializableScan.modulesWithClasses(root));
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
