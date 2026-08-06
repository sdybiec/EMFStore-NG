package com.humanfactor.emf.repository.admin.retention;

/** Caps the number of versions a project may accumulate (spec §13.2). */
public final class MaxVersionsQuotaPolicy implements QuotaPolicy {

    private final int maxVersions;

    public MaxVersionsQuotaPolicy(int maxVersions) {
        this.maxVersions = maxVersions;
    }

    @Override
    public void checkWithinQuota(int currentVersionCount, int incomingOperationCount) {
        if (currentVersionCount >= maxVersions) {
            throw new QuotaExceededException("version quota reached: " + maxVersions);
        }
    }
}
