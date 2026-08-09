package com.humanfactor.emf.repository.admin.retention;

/** Default quota policy (spec §16): no limit. */
public final class UnlimitedQuotaPolicy implements QuotaPolicy {

    @Override
    public void checkWithinQuota(int currentVersionCount, int incomingOperationCount) {
        // no limit
    }
}
