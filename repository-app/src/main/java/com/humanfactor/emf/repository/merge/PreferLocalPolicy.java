package com.humanfactor.emf.repository.merge;

/** Headless policy that always keeps the local side of a conflict (spec §3.2). */
public final class PreferLocalPolicy implements HeadlessMergePolicy {

    @Override
    public MergeChoice decide(Decision decision) {
        return MergeChoice.ACCEPT_LOCAL;
    }
}
