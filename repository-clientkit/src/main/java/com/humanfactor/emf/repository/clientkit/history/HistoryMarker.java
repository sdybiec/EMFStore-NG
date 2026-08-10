package com.humanfactor.emf.repository.clientkit.history;

/** Markers a history row can carry (drill-down {@code vellum-rcp-history-browser.md}). */
public enum HistoryMarker {

    /** The current head of the browsed branch. */
    HEAD,

    /** The local base version of the checked-out project space. */
    BASE
}
