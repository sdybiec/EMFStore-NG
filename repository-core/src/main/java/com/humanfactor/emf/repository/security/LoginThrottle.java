package com.humanfactor.emf.repository.security;

/**
 * Failed-login backoff for the {@code local} provider (spec §10, §13; ADR&nbsp;0003 Phase&nbsp;3). Consulted by
 * {@link com.humanfactor.emf.repository.security.server.LocalPasswordAuthenticationStrategy
 * LocalPasswordAuthenticationStrategy}: a subject that has failed too many times recently is rejected <em>before</em>
 * the password is even checked, and a successful login clears the count. The default binding is
 * {@link InMemoryLoginThrottle} (per-node, exponential backoff); {@link #NONE} disables throttling.
 *
 * <p>Prefer backoff to a permanent hard lock — a permanent lock lets an attacker deny a victim service by
 * failing their logins on purpose (ADR&nbsp;0003, "Account protection: permanent hard lockout — Rejected").
 */
public interface LoginThrottle {

    /** A no-op throttle: never locks. The default when {@code vellum.auth.local.max-login-failures} is unset. */
    LoginThrottle NONE = new LoginThrottle() {
        @Override
        public boolean isLocked(String subject) {
            return false;
        }

        @Override
        public void recordFailure(String subject) {
        }

        @Override
        public void recordSuccess(String subject) {
        }
    };

    /** Whether {@code subject} is currently locked out (reject the login without checking the password). */
    boolean isLocked(String subject);

    /** Records a failed login for {@code subject}; may transition it to locked. */
    void recordFailure(String subject);

    /** Clears {@code subject}'s failure count after a successful login. */
    void recordSuccess(String subject);
}
