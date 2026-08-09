package com.humanfactor.emf.repository.merge;

/** Headless policy that always keeps the incoming side of a conflict (spec §3.2). */
public final class PreferIncomingPolicy implements HeadlessMergePolicy {

    @Override
    public MergeChoice decide(Decision decision) {
        return MergeChoice.ACCEPT_INCOMING;
    }
}
