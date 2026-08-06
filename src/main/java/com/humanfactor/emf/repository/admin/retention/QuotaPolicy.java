package com.humanfactor.emf.repository.admin.retention;

/**
 * Per-project quota policy (spec §13.2, §14.7), enforced at commit time. Throws
 * {@link QuotaExceededException} when a limit would be exceeded.
 */
public interface QuotaPolicy {

    void checkWithinQuota(int currentVersionCount, int incomingOperationCount);
}
