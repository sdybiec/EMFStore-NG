package com.humanfactor.emf.repository.conflict;

import com.humanfactor.emf.repository.operation.AbstractOperation;

/**
 * Pluggable conflict-detection strategy (spec §8.3). Defines the two relations the
 * detector relies on:
 *
 * <ul>
 *   <li>{@link #conflicts} — the severity at which two operations conflict (§8.5).</li>
 *   <li>{@link #requires} — whether operation {@code a} needs operation {@code b} to be
 *       applicable (§8.4); used to keep required operations together when merging.</li>
 * </ul>
 *
 * <p>Both must be conservative approximations: they may over-report but must never miss
 * a real conflict/requirement (spec §8.2).
 */
public interface ConflictDetectionStrategy {

    /** The severity at which {@code a} and {@code b} conflict (possibly {@link Severity#NONE}). */
    Severity conflicts(AbstractOperation a, AbstractOperation b);

    /** Whether {@code a} requires {@code b}. */
    boolean requires(AbstractOperation a, AbstractOperation b);
}
