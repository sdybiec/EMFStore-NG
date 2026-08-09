package com.humanfactor.emf.repository.server.quota;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.api.quota.QuotaUsage;

/**
 * The no-op {@link CommitQuota} default (spec §13.2): every reservation succeeds and nothing is
 * accounted, so a scope's quota is off until a real budget is configured. Used as the default
 * tenant budget on {@link SecuredRepositoryService}, keeping the commit path uniform without
 * imposing a limit.
 */
public final class UnlimitedCommitQuota implements CommitQuota {

    private static final Reservation NOOP = new Reservation() {
        @Override
        public void confirm() {
        }

        @Override
        public void cancel() {
        }
    };

    @Override
    public Reservation reserve(String subject, int operations) {
        return NOOP;
    }

    @Override
    public QuotaUsage usage(String subject) {
        return new QuotaUsage(0, 0);
    }
}
