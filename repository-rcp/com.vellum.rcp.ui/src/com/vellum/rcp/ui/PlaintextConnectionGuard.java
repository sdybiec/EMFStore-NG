package com.vellum.rcp.ui;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.swt.widgets.Shell;

/**
 * Guards against putting a password on the wire in cleartext. Password authentication carries the password in the login
 * request, so a non-TLS ("http") connection to anything but the local machine exposes it to anyone on the network path.
 * This applies the {@link PlaintextPolicy} the caller supplies — allow, warn, or refuse — at the moment a connect
 * would send one. The policy arrives as an argument because this guard is in the reusable kit: it used to read
 * {@code VellumPreferences} and name that preference page in its refusal, which was correct in exactly one
 * application. Where the policy comes from is the host's business; the Vellum Workbench still reads it from its
 * own preferences and passes it in.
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
        return isIpv4LoopbackLiteral(h);
    }

    /**
     * Whether {@code h} is a numeric IPv4 literal in {@code 127.0.0.0/8}.
     *
     * <h2>This replaced {@code h.startsWith("127.")}, which was a security defect</h2>
     * That line carried the comment <i>"127.0.0.0/8 is entirely loopback"</i>, which is true of the address
     * block and not of the string prefix. {@code 127.0.0.1.evil.com} starts "127." and is a registrable name
     * that resolves wherever its owner points it — so the guard read it as the local machine and permitted a
     * password in cleartext to a remote server, silently, whatever the policy. Exactly what {@link #isLoopback}'s
     * own javadoc promises not to do: it is lexical so a hostile <em>resolver</em> cannot produce a safe verdict,
     * and a hostile <em>name</em> could.
     *
     * <h2>The discriminator is that every part is numeric</h2>
     * A registrable hostname cannot have an all-digits final label, so a dotted string whose parts are all
     * numeric is an address literal and not a name somebody can own. That is what separates the lookalike from
     * the real thing without resolving anything — and it keeps the legitimate shorthands:
     * {@code 127.1} is loopback through every resolver, and rejecting it would have warned a user who was never
     * at risk.
     *
     * <p>One to four parts, each a number no greater than 255, the first exactly 127. A single part
     * ({@code 2130706433}, the 32-bit form) is therefore <b>not</b> recognised, which over-warns rather than
     * under-warns and is the direction to err in.
     */
    private static boolean isIpv4LoopbackLiteral(String h) {
        String[] parts = h.split("\\.", -1);
        if (parts.length < 1 || parts.length > 4) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) {
                    return false; // a label with a letter in it is a name, not an address
                }
            }
            if (Integer.parseInt(part) > 255) {
                return false;
            }
        }
        return Integer.parseInt(parts[0]) == 127;
    }

    /**
     * Applies the policy for an interactive connect, where a {@link Shell} is available to prompt. Returns {@code true}
     * to proceed, {@code false} to abort. Silent always proceeds; warn asks for confirmation on an exposed connection;
     * refuse blocks it with an explanation.
     */
    public static boolean permitInteractive(Shell shell, String host, boolean tls, PlaintextPolicy policy) {
        if (!exposesPassword(host, tls)) {
            return true;
        }
        if (policy == PlaintextPolicy.REFUSE) {
            // The remedy names no preference page: this guard is in the reusable kit and does not know whether
            // the host has one, what it is called, or where in its menus it lives. It used to say "Vellum ▸
            // Preferences", which was accurate in exactly one application.
            MessageDialog.openError(shell, "Insecure connection blocked",
                    "Refusing to send your password unencrypted to " + host + " (no TLS).\n\n"
                            + "Enable TLS on the connection, or relax this application's policy for sending a "
                            + "password over an unencrypted connection.");
            return false;
        }
        if (policy == PlaintextPolicy.WARN) {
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
    public static boolean permitUnattended(String host, boolean tls, PlaintextPolicy policy) {
        if (!exposesPassword(host, tls)) {
            return true;
        }
        return policy != PlaintextPolicy.REFUSE;
    }
}
