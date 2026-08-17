package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.net.TrustStoreManager;
import com.vellum.workbench.ui.preferences.CertificatesPreferencePage;
import com.vellum.workbench.ui.session.VellumTrustStore;
import java.io.InputStream;
import org.eclipse.jface.preference.PreferenceDialog;
import org.eclipse.jface.preference.PreferenceManager;
import org.eclipse.jface.preference.PreferenceNode;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.eclipse.swtbot.swt.finder.utils.SWTUtils;
import org.eclipse.ui.PlatformUI;
import org.junit.After;
import org.junit.Test;

/**
 * The P6 Certificates preference page over the workbench truststore ({@link VellumTrustStore}): imports a server
 * certificate into the managed store, opens the Certificates preferences, and screenshots the page listing it — the
 * Vellum counterpart to EMFStore's certificate manager. The real TLS trust-gating (a self-signed server accepted only
 * after import) is proven headless in {@code CertificateTrustGatingTest}; this drives the RCP surface.
 */
public class CertificatesPreferenceLiveTest extends WorkbenchBotTest {

    private static final String ALIAS = "vellum-demo-server";
    private static final String PAGE_ID = "com.vellum.workbench.ui.preferences.certificates";

    @After
    public void tearDown() {
        VellumTrustStore.get().deleteCertificate(ALIAS); // keep the shared truststore clean for other tests
    }

    @Test
    public void theCertificatesPageListsAnImportedCertificate() throws Exception {
        // Import a certificate into the workbench truststore (the page reads the same managed store).
        TrustStoreManager store = VellumTrustStore.get();
        try (InputStream in = getClass().getResourceAsStream("/vellum-server.crt")) {
            store.importCertificate(ALIAS, in.readAllBytes());
        }
        assertTrue("the certificate is in the managed truststore",
                store.certificates().stream().anyMatch(c -> c.alias().equals(ALIAS)));

        // Open the Certificates page in a self-controlled, non-blocking PreferenceDialog (so we hold the shell and
        // avoid modal title-matching), render it, screenshot it, then close it.
        PreferenceDialog[] holder = new PreferenceDialog[1];
        UIThreadRunnable.syncExec((VoidResult) () -> {
            org.eclipse.swt.widgets.Shell parent = PlatformUI.getWorkbench().getActiveWorkbenchWindow().getShell();
            PreferenceManager manager = new PreferenceManager();
            manager.addToRoot(new PreferenceNode(PAGE_ID, new CertificatesPreferencePage()));
            PreferenceDialog dialog = new PreferenceDialog(parent, manager);
            dialog.setBlockOnOpen(false);
            dialog.open();
            dialog.getTreeViewer().setSelection(
                    new org.eclipse.jface.viewers.StructuredSelection(manager.getRootSubNodes()[0]));
            holder[0] = dialog;
        });

        bot.waitUntil(new org.eclipse.swtbot.swt.finder.waits.DefaultCondition() {
            @Override
            public boolean test() {
                return UIThreadRunnable.syncExec(() -> pageShowsAlias(holder[0]));
            }

            @Override
            public String getFailureMessage() {
                return "the Certificates page did not list the imported certificate";
            }
        });
        SWTUtils.captureScreenshot("target/screenshots/certificates-preference-page.png");
        UIThreadRunnable.syncExec((VoidResult) () -> holder[0].close());
    }

    /** Whether the dialog's Certificates page shows a table row for the imported alias. */
    private static boolean pageShowsAlias(PreferenceDialog dialog) {
        if (dialog == null || dialog.getShell() == null || dialog.getShell().isDisposed()) {
            return false;
        }
        for (org.eclipse.swt.widgets.Table table : tablesIn(dialog.getShell())) {
            for (org.eclipse.swt.widgets.TableItem item : table.getItems()) {
                if (ALIAS.equals(item.getText(0))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static java.util.List<org.eclipse.swt.widgets.Table> tablesIn(org.eclipse.swt.widgets.Composite root) {
        java.util.List<org.eclipse.swt.widgets.Table> tables = new java.util.ArrayList<>();
        for (org.eclipse.swt.widgets.Control child : root.getChildren()) {
            if (child instanceof org.eclipse.swt.widgets.Table table) {
                tables.add(table);
            } else if (child instanceof org.eclipse.swt.widgets.Composite composite) {
                tables.addAll(tablesIn(composite));
            }
        }
        return tables;
    }
}
