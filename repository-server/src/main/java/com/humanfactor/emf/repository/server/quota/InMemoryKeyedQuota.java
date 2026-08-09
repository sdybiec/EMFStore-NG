package com.humanfactor.emf.repository.server.quota;

import com.humanfactor.emf.repository.api.quota.QuotaUsage;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * The in-memory reservation engine shared by the identity- and tenant-scoped commit quotas
 * (spec §13.2, §14.7). Enforces a per-subject cap on total commits and/or total operations for a
 * single node. Accounting is atomic per subject — reservation, confirm, and cancel all mutate the
 * subject's account under its own monitor — so concurrent commits for one subject cannot together
 * exceed the budget. The {@code subjectNoun} and {@code onExceeded} factory make the thrown
 * exception scope-specific (identity vs tenant) without duplicating this logic. A limit of
 * {@link #UNLIMITED} (-1) disables that dimension.
 */
final class InMemoryKeyedQuota implements CommitQuota {

    static final long UNLIMITED = -1;

    private volatile long maxCommits;      // runtime-mutable budget
    private volatile long maxOperations;   // runtime-mutable budget
    private final String subjectNoun;
    private final Function<String, RuntimeException> onExceeded;
    private final Map<String, Account> accounts = new ConcurrentHashMap<>();

    InMemoryKeyedQuota(long maxCommits, long maxOperations, String subjectNoun,
                       Function<String, RuntimeException> onExceeded) {
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
        this.subjectNoun = subjectNoun;
        this.onExceeded = onExceeded;
    }

    /**
     * Retunes the budget at runtime (an operator raising or lowering a cap live). Applies to the next
     * reservation — reservations already confirmed are untouched; a lowered cap simply rejects new commits until
     * usage falls back under it. {@link #UNLIMITED} (-1) disables a dimension.
     */
    @Override
    public void reconfigure(long maxCommits, long maxOperations) {
        if (maxCommits < UNLIMITED || maxOperations < UNLIMITED) {
            throw new IllegalArgumentException("budget must be >= 0 or UNLIMITED (-1)");
        }
        this.maxCommits = maxCommits;
        this.maxOperations = maxOperations;
    }

    @Override
    public Reservation reserve(String subject, int operations) {
        if (operations < 0) {
            throw new IllegalArgumentException("operations must be >= 0: " + operations);
        }
        Account account = accounts.computeIfAbsent(subject, k -> new Account());
        synchronized (account) {
            long projectedCommits = account.committedCommits + account.reservedCommits + 1;
            long projectedOperations = account.committedOperations + account.reservedOperations + operations;
            if (maxCommits != UNLIMITED && projectedCommits > maxCommits) {
                throw onExceeded.apply("commit quota exceeded for " + subjectNoun + " '" + subject
                        + "': limit " + maxCommits + " commits");
            }
            if (maxOperations != UNLIMITED && projectedOperations > maxOperations) {
                throw onExceeded.apply("operation quota exceeded for " + subjectNoun + " '" + subject
                        + "': limit " + maxOperations + " operations");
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
    public QuotaUsage usage(String subject) {
        Account account = accounts.get(subject);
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
