package com.vellum.workbench.ui.logging;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * A failure described for a person reading an error dialog: its message, then each cause's <b>type</b> and
 * message, which is where the diagnosis usually is.
 *
 * <h2>Why this exists</h2>
 * The Connect dialog used to show {@code failed.getMessage()} alone, and nothing logged the exception. For an
 * unreachable server that is <i>"transport failure calling http://localhost:50498"</i>, the transport layer's
 * wrapper. Whether the connection was refused, reset or rejected for its certificate lives only in the cause,
 * and the cause went nowhere: not in the dialog, not in the console, not in the workbench log. A user running
 * two workbenches on one machine reported exactly that and had nothing to go on.
 *
 * <p>The cause's <b>type</b> is shown, not only its message, because the JDK's {@code ConnectException} from
 * {@code HttpClient} usually has no message: its class name is the whole of what it says.
 */
public final class FailureText {

    private FailureText() {
    }

    /**
     * {@code failed}'s message, then one {@code caused by Type: message} line per distinct cause, outermost first.
     * A self-referential or cyclic cause chain is walked once.
     */
    public static String withCauses(Throwable failed) {
        StringBuilder text = new StringBuilder(String.valueOf(failed.getMessage()));
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        seen.add(failed);
        for (Throwable cause = failed.getCause(); cause != null && seen.add(cause); cause = cause.getCause()) {
            String message = cause.getMessage();
            text.append("\ncaused by ").append(cause.getClass().getSimpleName());
            if (message != null && !message.isBlank()) {
                text.append(": ").append(message);
            }
        }
        return text.toString();
    }
}
