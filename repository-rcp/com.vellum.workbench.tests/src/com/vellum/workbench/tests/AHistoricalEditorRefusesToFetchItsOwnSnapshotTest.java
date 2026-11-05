package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.version.VersionId;
import com.vellum.workbench.emf.ModelEditorOpener;
import com.vellum.workbench.emf.ReflectiveModelEditorInput;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.core.runtime.ILogListener;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * Opening a historical version in the reflective editor <b>refuses</b> an input that does not already carry its
 * snapshot, rather than fetching one.
 *
 * <h2>What this is the test for</h2>
 * {@code ReflectiveModelEditor#init} was on {@code display-thread-transport-calls.txt} because
 * {@code initHistorical} called {@code session.client().checkoutVersion(…)} inline — a server round trip on the
 * display thread, with an editor opening on top of it. {@code OpenVersionHandler} now fetches the snapshot off
 * the display thread and hands it over on the editor input, and the editor's historical path <b>has no
 * fallback</b>: a fallback that reaches the wire on the display thread is the inventory entry, whether or not
 * anything takes it.
 *
 * <p>That is a contract, not an implementation detail, so it is worth a test: <b>the editor is a viewer over
 * history, not a fetcher of it.</b>
 *
 * <h2>Why the message, and not merely that the open failed</h2>
 * The four-argument {@code ReflectiveModelEditorInput} constructor — project, name, nsURI, version, no snapshot —
 * is the <em>identity</em> form, what {@code findEditor} is asked with. Handing it to {@code openEditor} is
 * exactly the mistake a future caller makes, and the old and new behaviours are told apart only by which failure
 * comes back:
 *
 * <ul>
 *   <li><b>before:</b> with no session connected, {@code initHistorical} failed with <i>"Connect to a server to
 *       open a historical version."</i> — and with one connected it would have fetched, on this thread;</li>
 *   <li><b>after:</b> it refuses before looking for a session at all, naming what the caller must do.</li>
 * </ul>
 *
 * Asserting the <em>new</em> message is therefore what makes this a test of the fix and not a test that
 * something went wrong — and it is why the test needs no server: the refusal now sits ahead of every session
 * lookup. The metamodel ({@code EXTLibrary}, registered in this product) resolves first, so {@code init}
 * genuinely reaches the historical branch rather than failing earlier on an unregistered namespace.
 *
 * <h2>A PartInitException from init does not reach the caller — so the opener puts it back</h2>
 * The obvious shape — {@code try { openReflective(…) } catch (PartInitException refused)} — <b>never caught
 * anything</b>. Measured: {@code page.openEditor} swallows the exception, substitutes
 * {@code org.eclipse.ui.internal.ErrorEditorPart} and <b>returns normally</b>, with the failed input's own title
 * and tooltip on the tab. The first version of this test asserted on a thrown exception and failed with
 * <i>"the editor opened"</i>, which is how the platform's behaviour came to light — and it meant every
 * {@code catch (PartInitException)} in this workbench, {@code OpenVersionHandler}'s and
 * {@code OpenModelHandler}'s included, was dead for the likeliest failure there is.
 *
 * <p>That was raised rather than fixed at the time, because how editor-open failures reach a user is a design
 * decision. It has since been taken: {@code ModelEditorOpener.openOrReport} detects the substitution by asking
 * whether the part is the one requested, closes the dead tab and re-raises, so the handlers' own messages — which
 * carry the project and version the editor does not know — can be shown. <b>This test now asserts both halves</b>:
 * that the open throws rather than returning, and that no tab is left behind.
 *
 * <p>The reason is still read from the platform log rather than the exception, and deliberately: the status lives
 * on an internal part, so the opener's message names the context and points at the Error Log for the detail. What
 * this test checks is that the detail is genuinely there.
 *
 * <p>So the reason is read where the platform actually puts it: an {@link ILogListener} registered for the
 * duration of the open, whose statuses are flattened with their whole cause chain (the refusal's message sits on
 * a cause, not the top-level status).
 */
public final class AHistoricalEditorRefusesToFetchItsOwnSnapshotTest extends WorkbenchBotTest {

    private static final String REFLECTIVE_EDITOR = "com.vellum.workbench.emf.ReflectiveModelEditor";

    @Test
    public void anUnpreparedHistoricalInputIsRefusedRatherThanFetched() {
        List<String> logged = new CopyOnWriteArrayList<>();
        ILogListener capture = (status, plugin) -> logged.add(describe(status));
        Platform.addLogListener(capture);
        String partType;
        try {
            partType = onUiThread((Result<String>) () -> {
                IWorkbenchPage page = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage();
                ReflectiveModelEditorInput identity = new ReflectiveModelEditorInput(
                        "history-viewer-uitest", "Extended Library", EXTLibraryPackage.eNS_URI,
                        VersionId.of("a-version-nobody-fetched"));
                IEditorPart opened = null;
                try {
                    opened = new ModelEditorOpener().openReflective(page, identity);
                    return opened.getClass().getName();
                } catch (Exception refused) {
                    logged.add(describe(refused));
                    return "threw: " + refused.getClass().getName();
                } finally {
                    if (opened != null) {
                        page.closeEditor(opened, false);
                    }
                }
            });
        } finally {
            Platform.removeLogListener(capture);
        }

        assertTrue("a historical input with no snapshot produced a working " + REFLECTIVE_EDITOR + ", which it "
                        + "can only do by fetching the snapshot itself — on the display thread, which is the "
                        + "freeze this contract removed",
                !REFLECTIVE_EDITOR.equals(partType));
        assertTrue("openReflective RETURNED instead of throwing, so the platform's error-part substitution is "
                        + "reaching the caller again and every catch (PartInitException) around it is dead for "
                        + "an init failure. Got: " + partType,
                partType.startsWith("threw: "));
        assertTrue("the refusal left an editor tab open. A failed open should not leave a dead editor in the "
                        + "user's face: " + openTitles(),
                openTitles().stream().noneMatch(title -> title.contains("a-version-nobody-fetched")));
        String reasons = String.join(" | ", logged);
        assertTrue("the open did not succeed, but nothing said why it was refused. Part: " + partType
                        + ". Logged: " + reasons + ". The refusal has to name the contract, because "
                        + "\"the server is unreachable\" is the OLD failure — it means the editor would still "
                        + "have fetched had a server been connected.",
                reasons.contains("must be materialized before its editor opens"));
    }

    // ---------------------------------------------------------------------------------------------------------

    /** The titles of every editor currently open, for the assertion that a failed open left no tab behind. */
    private static List<String> openTitles() {
        return onUiThread((Result<List<String>>) () -> java.util.Arrays.stream(
                        PlatformUI.getWorkbench().getActiveWorkbenchWindow().getActivePage().getEditorReferences())
                .map(reference -> String.valueOf(reference.getTitle())).toList());
    }

    /** A status and its whole exception chain as text, since the refusal's message may sit on a cause. */
    private static String describe(IStatus status) {
        StringBuilder text = new StringBuilder(String.valueOf(status.getMessage()));
        for (IStatus child : status.getChildren()) {
            text.append(" / ").append(describe(child));
        }
        if (status.getException() != null) {
            text.append(" / ").append(describe(status.getException()));
        }
        return text.toString();
    }

    private static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder();
        for (Throwable current = failure; current != null && text.length() < 4000; current = current.getCause()) {
            text.append(current.getClass().getSimpleName()).append(": ").append(current.getMessage()).append(" <- ");
            if (current.getCause() == current) {
                break;
            }
        }
        return text.toString();
    }
}
