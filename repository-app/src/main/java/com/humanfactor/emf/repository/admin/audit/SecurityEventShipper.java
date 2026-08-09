package com.humanfactor.emf.repository.admin.audit;

import com.humanfactor.emf.repository.crypto.KeyUsageEvent;
import com.humanfactor.emf.repository.api.admin.AuditEvent;

/**
 * Ships <b>security</b> events to a SIEM (production-readiness PROD-08): denied key-opens and authentication
 * failures — the signals a security team pages on — turned into {@link AuditEvent}s and forwarded through an
 * {@link AuditSink}, the same shipping path as administrative audit events ({@link ShippingAuditLog}).
 *
 * <p>Wire it where those events originate: hand each {@link KeyUsageEvent} from the key-usage log through
 * {@link #onKeyUsage} (it forwards only denials), and call {@link #onAuthFailure} from the authentication
 * path on a rejected login. A SIEM then alerts on spikes — a burst of denied opens is a wrong-key or attack
 * signal; an auth-failure spike is credential stuffing. Details carry ids and reasons only, never a secret.
 */
public final class SecurityEventShipper {

    /** Audit action names, so SIEM rules can match on a stable key. */
    public static final String KEY_OPEN_DENIED = "security.key-open-denied";
    public static final String AUTH_FAILURE = "security.auth-failure";

    private final AuditSink sink;
    private final java.util.function.LongSupplier clock;

    public SecurityEventShipper(AuditSink sink) {
        this(sink, System::currentTimeMillis);
    }

    /** Test seam: inject a deterministic clock. */
    SecurityEventShipper(AuditSink sink, java.util.function.LongSupplier clock) {
        this.sink = sink;
        this.clock = clock;
    }

    /** Ships a denied key-usage event as a security audit event; a successful use is ignored. */
    public void onKeyUsage(KeyUsageEvent event) {
        if (event.denied()) {
            sink.ship(new AuditEvent("keyring", event.timestamp(), KEY_OPEN_DENIED,
                    "tenant:" + event.tenant(), event.operation() + " denied: " + event.detail()));
        }
    }

    /** Ships an authentication failure as a security audit event. */
    public void onAuthFailure(String username, String reason) {
        sink.ship(new AuditEvent(username == null ? "unknown" : username, clock.getAsLong(),
                AUTH_FAILURE, "login", reason));
    }
}
