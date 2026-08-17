package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;

import com.vellum.workbench.samples.extlibrary.ExtendedLibraryWizard;
import com.vellum.workbench.samples.extlibrary.GeneratorParameters;
import org.eclipse.jface.wizard.WizardDialog;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.ui.PlatformUI;
import org.junit.Test;

/**
 * Regression: "Generate Extended Library… → Finish" once failed with {@code SWTException: Widget is disposed} because
 * the handler read the wizard's {@code Text}/{@code Spinner} widgets <em>after</em> the dialog closed (Finish disposes
 * them). {@link ExtendedLibraryWizard} now captures the {@link GeneratorParameters} in {@code performFinish()} while
 * the widgets are alive and returns that snapshot from {@code parameters()}.
 *
 * <p>This reproduces the exact sequence deterministically: open the wizard, Finish (capture), close (dispose), then
 * read {@code parameters()}. Before the fix the final read threw; now it returns the captured snapshot. Requires a
 * display (run under {@code xvfb-run}).
 */
public class ExtendedLibraryWizardTest extends WorkbenchBotTest {

    @Test
    public void parametersCapturedAtFinishSurviveTheDialogClosing() {
        GeneratorParameters params = UIThreadRunnable.syncExec((Result<GeneratorParameters>) () -> {
            Shell parent = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
            ExtendedLibraryWizard wizard = new ExtendedLibraryWizard();
            WizardDialog dialog = new WizardDialog(parent, wizard);
            dialog.setBlockOnOpen(false);
            dialog.open();

            boolean finished = wizard.performFinish(); // reads the page's widgets while they are alive → captures
            dialog.close();                            // disposes the page's controls
            if (!finished) {
                throw new AssertionError("Finish should validate with the page's default parameters");
            }
            return wizard.parameters();                // must return the snapshot, not read disposed widgets
        });
        assertNotNull("parameters captured at Finish survive the dialog closing", params);
    }
}
