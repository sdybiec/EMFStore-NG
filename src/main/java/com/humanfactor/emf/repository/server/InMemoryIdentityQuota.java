package com.humanfactor.emf.repository.server;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-memory {@link IdentityQuota} (spec §13.2, §14.7): enforces a per-identity cap on total commits
 * and/or total operations for a single node. Accounting is atomic per identity — reservation,
 * confirm, and cancel all mutate the identity's account under its own monitor — so concurrent
 * commits from the same principal cannot together exceed the budget. A limit of {@link #UNLIMITED}
 * (-1) disables that dimension.
 */
public final class InMemoryIdentityQuota implements IdentityQuota {

    /** Sentinel: no cap on that dimension. */
    public static final long UNLIMITED = -1;

    private final long maxCommits;
    private final long maxOperations;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();

    public InMemoryIdentityQuota(long maxCommits, long maxOperations) {
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
    }

    /** A quota that caps total operations per identity, leaving the commit count unlimited. */
    public static InMemoryIdentityQuota ofMaxOperations(long maxOperations) {
        return new InMemoryIdentityQuota(UNLIMITED, maxOperations);
    }

    /** A quota that caps total commits per identity, leaving the operation count unlimited. */
    public static InMemoryIdentityQuota ofMaxCommits(long maxCommits) {
        return new InMemoryIdentityQuota(maxCommits, UNLIMITED);
    }

    @Override
    public Reservation reserve(String identity, int operations) {
        if (operations < 0) {
            throw new IllegalArgumentException("operations must be >= 0: " + operations);
        }
        Account account = accounts.computeIfAbsent(identity, k -> new Account());
        synchronized (account) {
            long projectedCommits = account.committedCommits + account.reservedCommits + 1;
            long projectedOperations = account.committedOperations + account.reservedOperations + operations;
            if (maxCommits != UNLIMITED && projectedCommits > maxCommits) {
                throw new IdentityQuotaExceededException(
                        "commit quota exceeded for '" + identity + "': limit " + maxCommits + " commits");
            }
            if (maxOperations != UNLIMITED && projectedOperations > maxOperations) {
                throw new IdentityQuotaExceededException(
                        "operation quota exceeded for '" + identity + "': limit " + maxOperations + " operations");
            }
            account.reservedCommits += 1;
            account.reservedOperations += operations;
        }
        return new Reservation() {
            private boolean settled;

            @Override
            public synchronized void confirm() {
                if (settled) {
                    return;
                }
                settled = true;
                synchronized (account) {
                    account.reservedCommits -= 1;
                    account.reservedOperations -= operations;
                    account.committedCommits += 1;
                    account.committedOperations += operations;
                }
            }

            @Override
            public synchronized void cancel() {
                if (settled) {
                    return;
                }
                settled = true;
                synchronized (account) {
                    account.reservedCommits -= 1;
                    account.reservedOperations -= operations;
                }
            }
        };
    }

    @Override
    public QuotaUsage usage(String identity) {
        Account account = accounts.get(identity);
        if (account == null) {
            return new QuotaUsage(0, 0);
        }
        synchronized (account) {
            return new QuotaUsage(account.committedCommits, account.committedOperations);
        }
    }

    private static final class Account {
        private long committedCommits;
        private long committedOperations;
        private long reservedCommits;
        private long reservedOperations;
    }
}
