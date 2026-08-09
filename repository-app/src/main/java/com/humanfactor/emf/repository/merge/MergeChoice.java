package com.humanfactor.emf.repository.merge;

/** The resolution of one merge decision (spec §9.1): which side of a conflict to keep. */
public enum MergeChoice {

    /** Keep the local operations; reject the conflicting incoming ones. */
    ACCEPT_LOCAL,

    /** Keep the incoming operations; reject the conflicting local ones. */
    ACCEPT_INCOMING
}
