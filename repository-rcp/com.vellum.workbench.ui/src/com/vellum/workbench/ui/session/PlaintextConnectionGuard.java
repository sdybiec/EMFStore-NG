package com.vellum.workbench.ui.session;

import com.vellum.workbench.ui.preferences.VellumPreferences;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;

/**
 * Guards against putting a password on the wire in cleartext. Password authentication carries the password in the login
 * request, so a non-TLS ("http") connection to anything but the local machine exposes it to anyone on the network path.
 * This applies the user's {@link VellumPreferences#CONNECT_PLAINTEXT_POLICY plaintext policy} — silent, warn (the
 * default), or refuse — at the moment a connect would send one.
 *
 * <p>A loopback host (the bundled Local Vellum, which is plaintext by design) is never at risk and is always allowed
 * whatever the policy, as is any TLS connection; only a cleartext connection to a <em>remote</em> host is gated. The
 * decision logic ({@link #exposesPassword}, {@link #isLoopback}) is pure and SWT-free; only the interactive prompt
 * touches the UI.
 */
public final class PlaintextConnectionGuard {

    private PlaintextConnectionGuard() {
    }

    /** Whether connecting to {@code host} with this TLS flag would send a password in cleartext (non-TLS, non-loopback). */
    public static boolean exposesPassword(String host, boolean tls) {
        return !tls && !isLoopback(host);
    }

    /**
     * Whether {@code host} names the local machine, where a plaintext connection never leaves the box. Purely lexical
     * (no DNS) so a hostile resolver can't turn a remote name into a "safe" verdict: the name {@code localhost}, the
     * IPv4 loopback block {@code 127.0.0.0/8}, and the IPv6 loopback {@code ::1}.
     */
    public static boolean isLoopback(String host) {
        if (host == null) {
            return false;
        }
        String h = host.trim();
        if (h.startsWith("[") && h.endsWith("]")) { // an IPv6 literal, e.g. [::1]
            h = h.substring(1, h.length() - 1);
        }
        if (h.isEmpty()) {
            return false;
        }
        if (h.equalsIgnoreCase("localhost")) {
            return true;
        }
        if (h.equals("::1") || h.equals("0:0:0:0:0:0:0:1")) {
            return true;
        }
        return h.startsWith("127."); // 127.0.0.0/8 is entirely loopback
    }

    /**
     * Applies the policy for an interactive connect, where a {@link Shell} is available to prompt. Returns {@code true}
     * to proceed, {@code false} to abort. Silent always proceeds; warn asks for confirmation on an exposed connection;
     * refuse blocks it with an explanation.
     */
    public static boolean permitInteractive(Shell shell, String host, boolean tls) {
        if (!exposesPassword(host, tls)) {
            return true;
        }
        String policy = VellumPreferences.getPlaintextPolicy();
        if (VellumPreferences.PLAINTEXT_REFUSE.equals(policy)) {
            MessageDialog.openError(shell, "Insecure connection blocked",
                    "Refusing to send your password unencrypted to " + host + " (no TLS).\n\n"
                            + "Enable TLS on the connection, or change the \"Password over an unencrypted connection\" "
                            + "setting in Vellum ▸ Preferences to Warn or Allow.");
            return false;
        }
        if (VellumPreferences.PLAINTEXT_WARN.equals(policy)) {
            return MessageDialog.openConfirm(shell, "Insecure connection",
                    "You are about to send your password unencrypted to " + host + " (no TLS). "
                            + "Anyone on the network path could read it.\n\nConnect anyway?");
        }
        return true; // silent
    }

    /**
     * Applies the policy for an unattended connect (start-up auto-reconnect: no user present to prompt). Only
     * {@code refuse} blocks — an exposed reconnect is skipped; silent and warn proceed, since warn's prompt belongs to
     * the moment the user actively connects, not a best-effort background reconnect.
     */
    public static boolean permitUnattended(String host, boolean tls) {
        if (!exposesPassword(host, tls)) {
            return true;
        }
        return !VellumPreferences.PLAINTEXT_REFUSE.equals(VellumPreferences.getPlaintextPolicy());
    }
}
