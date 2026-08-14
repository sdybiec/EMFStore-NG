package com.vellum.workbench.ui.dialogs;

import com.humanfactor.emf.repository.clientkit.sync.CommitPreview;
import com.humanfactor.emf.repository.clientkit.sync.CommitViewModel;
import com.vellum.workbench.ui.changetree.ChangeTree;
import com.vellum.workbench.ui.handlers.CommitHandler;
import org.eclipse.jface.dialogs.TitleAreaDialog;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * The Commit dialog (M5; drill-down {@code vellum-rcp-commit-update-dialogs.md}): previews the pending change set of
 * a {@link CommitViewModel} — each operation labelled by the shared {@link OperationRenderer} — and collects the log
 * message (optionally seeded from a previous message). Input + preview only; {@link CommitHandler} uploads pending
 * blobs and calls {@link CommitViewModel#commit} once the dialog is confirmed.
 */
public final class CommitDialog extends TitleAreaDialog {

    private final CommitViewModel viewModel;
    private final String title;
    private Text messageText;
    private String message = "";

    public CommitDialog(Shell parentShell, CommitViewModel viewModel) {
        this(parentShell, viewModel, "Commit Changes");
    }

    /** Same preview + message form under a caller-chosen title (Commit vs. the atomic Sync). */
    public CommitDialog(Shell parentShell, CommitViewModel viewModel, String title) {
        super(parentShell);
        this.viewModel = viewModel;
        this.title = title;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText(title);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        CommitPreview preview = viewModel.preview();
        setTitle(title);
        setMessage(preview.overallCount() + " change(s) in " + preview.compositeCount()
                + " operation(s) on " + preview.projectId());

        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(1, false));

        new Label(form, SWT.NONE).setText("Changes:");
        // A filterable, lazy tree grouped by composite: each operation carries a kind icon, and expands to its affected
        // element and any nested sub-operations. Preview equals payload — the tree is exactly what commit will send.
        Composite changes = ChangeTree.create(form, preview.operations(), viewModel.nameResolver());
        GridData opData = new GridData(SWT.FILL, SWT.FILL, true, true);
        opData.heightHint = 180;
        changes.setLayoutData(opData);

        java.util.List<String> previous = viewModel.previousMessages();
        if (!previous.isEmpty()) {
            new Label(form, SWT.NONE).setText("Reuse a previous message:");
            Combo previousCombo = new Combo(form, SWT.READ_ONLY | SWT.DROP_DOWN);
            previousCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
            for (String candidate : previous) {
                previousCombo.add(candidate);
            }
            previousCombo.addListener(SWT.Selection, event -> messageText.setText(previousCombo.getText()));
        }

        new Label(form, SWT.NONE).setText("Message:");
        messageText = new Text(form, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
        GridData messageData = new GridData(SWT.FILL, SWT.FILL, true, true);
        messageData.heightHint = 70;
        messageText.setLayoutData(messageData);

        return area;
    }

    @Override
    protected void okPressed() {
        String entered = messageText.getText().trim();
        if (entered.isEmpty()) {
            setErrorMessage("A commit message is required.");
            return;
        }
        message = entered;
        super.okPressed();
    }

    public String message() {
        return message;
    }
}
