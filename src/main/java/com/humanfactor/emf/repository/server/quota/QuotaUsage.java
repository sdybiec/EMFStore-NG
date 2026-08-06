package com.humanfactor.emf.repository.server.quota;

/**
 * A snapshot of an identity's <em>confirmed</em> consumption against its {@link IdentityQuota}
 * (spec §13.2): the number of commits it has landed and the total operations they carried.
 * In-flight reservations are not counted — only committed usage.
 */
public record QuotaUsage(long commits, long operations) {
}
