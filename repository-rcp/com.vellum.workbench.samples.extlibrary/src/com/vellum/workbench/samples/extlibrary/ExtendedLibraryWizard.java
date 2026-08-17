package com.vellum.workbench.samples.extlibrary;

import org.eclipse.jface.wizard.Wizard;

/**
 * The Extended Library deploy wizard: a single parameter page ({@link ExtendedLibraryWizardPage}) that collects the
 * {@link GeneratorParameters}. The wizard itself does no provisioning — {@link GenerateExtendedLibraryHandler} reads
 * {@link #parameters()} after the dialog closes and runs the generate-and-provision work under a progress dialog,
 * mirroring the Gutenberg "Load Example" flow. Keeping the wizard side-effect-free means Cancel is truly a no-op.
 */
public final class ExtendedLibraryWizard extends Wizard {

    private final ExtendedLibraryWizardPage page = new ExtendedLibraryWizardPage();

    /** Snapshot captured in {@link #performFinish()} while the page's widgets are still alive; see {@link #parameters()}. */
    private GeneratorParameters captured;

    public ExtendedLibraryWizard() {
        setWindowTitle("Generate Extended Library");
    }

    @Override
    public void addPages() {
        addPage(page);
    }

    /**
     * The parameters entered on the page; valid once {@link #performFinish()} has returned {@code true}. Returns the
     * snapshot captured at Finish, <em>not</em> a live widget read: the caller reads this after the dialog has closed,
     * by which point the page's controls are disposed (reading them would throw {@code SWTException: Widget is disposed}).
     */
    public GeneratorParameters parameters() {
        return captured;
    }

    @Override
    public boolean performFinish() {
        // Read the page's widgets here, while they are still alive, and cache the result for parameters().
        // Finish is enabled only while the page validates, so currentParameters() is non-null.
        captured = page.currentParameters();
        return captured != null;
    }
}
