package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * The no-op {@link IdentityQuota} default (spec §13.2): every reservation succeeds and nothing is
 * accounted, so identity quotas are off until a real budget is configured. Keeps the secured
 * commit path uniform — it always reserves/confirms — without imposing a limit.
 */
public final class UnlimitedIdentityQuota implements IdentityQuota {

    private static final Reservation NOOP = new Reservation() {
        @Override
        public void confirm() {
        }

        @Override
        public void cancel() {
        }
    };

    @Override
    public Reservation reserve(String identity, int operations) {
        return NOOP;
    }

    @Override
    public QuotaUsage usage(String identity) {
        return new QuotaUsage(0, 0);
    }
}
