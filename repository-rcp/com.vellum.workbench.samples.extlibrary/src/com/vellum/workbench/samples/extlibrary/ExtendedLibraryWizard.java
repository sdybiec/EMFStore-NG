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

    public ExtendedLibraryWizard() {
        setWindowTitle("Generate Extended Library");
    }

    @Override
    public void addPages() {
        addPage(page);
    }

    /** The parameters entered on the page; valid once {@link #performFinish()} has returned {@code true}. */
    public GeneratorParameters parameters() {
        return page.currentParameters();
    }

    @Override
    public boolean performFinish() {
        // Finish is enabled only while the page validates, so currentParameters() is non-null here.
        return page.currentParameters() != null;
    }
}
