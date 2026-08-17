package com.vellum.workbench.samples.extlibrary;

import org.eclipse.jface.wizard.WizardPage;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.ModifyListener;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;

/**
 * The single parameter page of the Extended Library deploy wizard: spinners for the item and people counts, a
 * checkbox for the employee hierarchy, and a seed field. It opens pre-filled with {@link GeneratorParameters#defaults()}
 * (the reference {@code LibraryTestDataGenerator} configuration) so "Finish" straightaway reproduces that model.
 *
 * <p>The page validates as the user types — {@link #currentParameters()} returns {@code null} and an error message is
 * shown whenever the fields don't form a valid {@link GeneratorParameters} (e.g. books requested with zero writers),
 * which keeps the invalid state from ever reaching the generator.
 */
public final class ExtendedLibraryWizardPage extends WizardPage {

    private static final int SPINNER_MAX = 100_000;

    private Spinner books;
    private Spinner writers;
    private Spinner borrowers;
    private Spinner videoCassettes;
    private Spinner magazines;
    private Spinner booksOnTape;
    private Spinner branches;
    private Button employees;
    private Text seed;

    public ExtendedLibraryWizardPage() {
        super("extendedLibraryParameters");
        setTitle("Generate Extended Library");
        setDescription("Choose how much synthetic content to generate. A fixed seed makes the model reproducible.");
    }

    @Override
    public void createControl(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(2, false));

        GeneratorParameters d = GeneratorParameters.defaults();
        ModifyListener revalidate = e -> validate();

        books = countSpinner(area, "Books:", d.books(), revalidate);
        writers = countSpinner(area, "Writers:", d.writers(), revalidate);
        borrowers = countSpinner(area, "Borrowers:", d.borrowers(), revalidate);
        videoCassettes = countSpinner(area, "Video cassettes:", d.videoCassettes(), revalidate);
        magazines = countSpinner(area, "Magazines:", d.magazines(), revalidate);
        booksOnTape = countSpinner(area, "Books on tape:", d.booksOnTape(), revalidate);
        branches = countSpinner(area, "Branches:", d.branches(), revalidate);

        new Label(area, SWT.NONE).setText("Employees:");
        employees = new Button(area, SWT.CHECK);
        employees.setText("Populate the employee/manager hierarchy");
        employees.setSelection(d.employees());

        new Label(area, SWT.NONE).setText("Seed:");
        seed = new Text(area, SWT.BORDER);
        seed.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        seed.setText(Long.toString(d.seed()));
        seed.addModifyListener(revalidate);

        setControl(area);
        validate();
    }

    private static Spinner countSpinner(Composite parent, String label, int initial, ModifyListener listener) {
        new Label(parent, SWT.NONE).setText(label);
        Spinner spinner = new Spinner(parent, SWT.BORDER);
        spinner.setMinimum(0);
        spinner.setMaximum(SPINNER_MAX);
        spinner.setSelection(initial);
        spinner.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        spinner.addModifyListener(listener);
        return spinner;
    }

    /**
     * The parameters currently entered, or {@code null} if the page is not valid. Building the record runs its own
     * validation; any {@link IllegalArgumentException} it raises becomes the page's error message.
     */
    public GeneratorParameters currentParameters() {
        long seedValue;
        try {
            seedValue = Long.parseLong(seed.getText().trim());
        } catch (NumberFormatException notANumber) {
            return null;
        }
        try {
            return new GeneratorParameters(
                    books.getSelection(),
                    writers.getSelection(),
                    borrowers.getSelection(),
                    videoCassettes.getSelection(),
                    magazines.getSelection(),
                    booksOnTape.getSelection(),
                    branches.getSelection(),
                    employees.getSelection(),
                    seedValue);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private void validate() {
        if (seed.getText().trim().isEmpty() || !isLong(seed.getText().trim())) {
            fail("Seed must be a whole number.");
            return;
        }
        GeneratorParameters params = currentParameters();
        if (params == null) {
            fail("Books and books-on-tape need at least one writer to author them.");
            return;
        }
        setErrorMessage(null);
        setMessage("Will generate " + params.totalItems() + " items across "
                + (params.branches() + 1) + " librar" + (params.branches() == 0 ? "y" : "ies") + ".");
        setPageComplete(true);
    }

    private void fail(String message) {
        setErrorMessage(message);
        setPageComplete(false);
    }

    private static boolean isLong(String text) {
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException notALong) {
            return false;
        }
    }
}
