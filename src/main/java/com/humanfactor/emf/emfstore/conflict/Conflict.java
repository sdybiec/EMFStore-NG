package com.humanfactor.emf.emfstore.conflict;

import com.humanfactor.emf.emfstore.operation.AbstractOperation;

/**
 * A detected conflict between a local operation and an incoming operation, at a given
 * {@link Severity} (spec §8).
 */
public record Conflict(AbstractOperation local, AbstractOperation incoming, Severity severity) {
}
