package com.vellum.workbench.ui.preferences;

import com.humanfactor.emf.repository.clientkit.net.TrustStoreManager;
import com.humanfactor.emf.repository.clientkit.net.TrustStoreManager.CertificateInfo;
import com.vellum.workbench.ui.session.VellumTrustStore;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.eclipse.jface.dialogs.InputDialog;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Table;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

/**
 * The Certificates preference page (P6 certificate management; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.6): manages the {@link VellumTrustStore workbench truststore}
 * of pinned/self-signed server certificates — the Vellum counterpart to EMFStore's certificate manager. Lists the
 * imported certificates (alias, subject, expiry) and lets the user <b>Import…</b> a certificate file (PEM/DER) under an
 * alias or <b>Remove</b> one. A TLS connect trusts these in addition to the public CAs.
 */
public final class CertificatesPreferencePage extends PreferencePage implements IWorkbenchPreferencePage {

    private static final DateTimeFormatter DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneId.systemDefault());

    private TableViewer viewer;

    @Override
    public void init(IWorkbench workbench) {
        setDescription("Server certificates the workbench trusts for TLS connections, in addition to the public "
                + "certificate authorities. Import a self-hosted or self-signed server's certificate to connect to it "
                + "securely.");
        noDefaultAndApplyButton();
    }

    @Override
    protected Control createContents(Composite parent) {
        Composite area = new Composite(parent, SWT.NONE);
        area.setLayout(new GridLayout(2, false));
        area.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        viewer = new TableViewer(area, SWT.BORDER | SWT.FULL_SELECTION | SWT.SINGLE | SWT.V_SCROLL | SWT.H_SCROLL);
        Table table = viewer.getTable();
        table.setHeaderVisible(true);
        table.setLinesVisible(true);
        GridData tableData = new GridData(SWT.FILL, SWT.FILL, true, true);
        tableData.verticalSpan = 3;
        table.setLayoutData(tableData);
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        column("Alias", 140, CertificateInfo::alias);
        column("Subject", 260, CertificateInfo::subject);
        column("Expires", 100, info -> DATE.format(info.notAfter()));

        button(area, "Import…", this::importCertificate);
        Button remove = button(area, "Remove", this::removeCertificate);
        remove.setEnabled(false);
        viewer.addSelectionChangedListener(event -> remove.setEnabled(!event.getSelection().isEmpty()));
        new Label(area, SWT.NONE).setLayoutData(new GridData(SWT.FILL, SWT.FILL, false, true)); // filler

        refresh();
        return area;
    }

    private void importCertificate() {
        FileDialog dialog = new FileDialog(getShell(), SWT.OPEN);
        dialog.setText("Import Certificate");
        dialog.setFilterExtensions(new String[] {"*.pem;*.crt;*.cer;*.der", "*.*"});
        String file = dialog.open();
        if (file == null) {
            return;
        }
        InputDialog aliasDialog = new InputDialog(getShell(), "Import Certificate",
                "A name for this certificate:", defaultAlias(file),
                alias -> alias == null || alias.isBlank() ? "Enter an alias." : null);
        if (aliasDialog.open() != Window.OK) {
            return;
        }
        try {
            store().importCertificate(aliasDialog.getValue().trim(), java.nio.file.Path.of(file));
            refresh();
        } catch (RuntimeException failed) {
            MessageDialog.openError(getShell(), "Import Certificate",
                    "Could not import the certificate.\n\n" + failed.getMessage());
        }
    }

    private void removeCertificate() {
        if (viewer.getSelection() instanceof IStructuredSelection selection
                && selection.getFirstElement() instanceof CertificateInfo info
                && MessageDialog.openConfirm(getShell(), "Remove Certificate",
                        "Stop trusting the certificate '" + info.alias() + "'?")) {
            store().deleteCertificate(info.alias());
            refresh();
        }
    }

    private void refresh() {
        List<CertificateInfo> certs = store().certificates();
        viewer.setInput(certs);
    }

    private static TrustStoreManager store() {
        return VellumTrustStore.get();
    }

    private static String defaultAlias(String path) {
        String name = java.nio.file.Path.of(path).getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private void column(String title, int width, java.util.function.Function<CertificateInfo, String> value) {
        TableViewerColumn column = new TableViewerColumn(viewer, SWT.NONE);
        column.getColumn().setText(title);
        column.getColumn().setWidth(width);
        column.setLabelProvider(new ColumnLabelProvider() {
            @Override
            public String getText(Object element) {
                return element instanceof CertificateInfo info ? value.apply(info) : "";
            }
        });
    }

    private Button button(Composite parent, String text, Runnable action) {
        Button button = new Button(parent, SWT.PUSH);
        button.setText(text);
        button.setLayoutData(new GridData(SWT.FILL, SWT.TOP, false, false));
        button.addListener(SWT.Selection, e -> action.run());
        return button;
    }
}
