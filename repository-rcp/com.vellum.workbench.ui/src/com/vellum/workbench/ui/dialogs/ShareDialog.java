package com.vellum.workbench.ui.dialogs;

import com.vellum.workbench.ui.handlers.ShareHandler;
import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

/**
 * The Share dialog (M4; drill-down {@code vellum-rcp-share-checkout.md} §4): collects the server project id (the
 * local name by default) and the initial log message for promoting a local project to the connected server. Input
 * only — the {@link ShareHandler} performs the transport {@code share} and the workspace transition.
 */
final public class ShareDialog extends Dialog {

    private Text idText;
    private Text messageText;
    private String projectId;
    private String message = "";

    public ShareDialog(Shell parent, String defaultProjectId) {
        super(parent);
        this.projectId = defaultProjectId == null ? "" : defaultProjectId;
    }

    @Override
    protected void configureShell(Shell shell) {
        super.configureShell(shell);
        shell.setText("Share Project");
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite area = (Composite) super.createDialogArea(parent);
        Composite form = new Composite(area, SWT.NONE);
        form.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        form.setLayout(new GridLayout(2, false));

        new Label(form, SWT.NONE).setText("Project id:");
        idText = new Text(form, SWT.BORDER);
        idText.setText(projectId);
        idText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        new Label(form, SWT.NONE).setText("Initial log:");
        messageText = new Text(form, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL);
        GridData messageLayout = new GridData(SWT.FILL, SWT.FILL, true, true);
        messageLayout.heightHint = 60;
        messageLayout.widthHint = 320;
        messageText.setLayoutData(messageLayout);

        return area;
    }

    @Override
    protected void okPressed() {
        projectId = idText.getText().trim();
        message = messageText.getText().trim();
        super.okPressed();
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, "Share", true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }

    public String projectId() {
        return projectId;
    }

    public String message() {
        return message;
    }
}
