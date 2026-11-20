package com.vellum.rcp.ui.dialogs;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;

/**
 * One line of context above a change dialog's tree, with an information icon: something the user may want to know
 * before confirming, which is not a problem with what they are confirming.
 *
 * <p>The dialogs here know nothing about where the line comes from. The Vellum Workbench uses it to say who else is
 * working where the changes land; another host may say anything else, or nothing.
 */
public final class HintLine {

    private HintLine() {
    }

    /** Adds the line to {@code parent}, a one-column grid; does nothing for a {@code null} or blank hint. */
    public static void create(Composite parent, String hint) {
        if (hint == null || hint.isBlank()) {
            return;
        }
        Composite row = new Composite(parent, SWT.NONE);
        row.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        row.setLayout(layout);
        Label icon = new Label(row, SWT.NONE);
        icon.setImage(JFaceResources.getImage(Dialog.DLG_IMG_MESSAGE_INFO));
        icon.setLayoutData(new GridData(SWT.BEGINNING, SWT.BEGINNING, false, false));
        Label text = new Label(row, SWT.WRAP);
        text.setText(hint);
        GridData textData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        textData.widthHint = 420; // wrap rather than widen the dialog
        text.setLayoutData(textData);
    }
}
