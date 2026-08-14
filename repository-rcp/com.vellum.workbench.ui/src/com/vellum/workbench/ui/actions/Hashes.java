package com.vellum.workbench.ui.actions;

/** Short forms of content/version hashes for compact table cells (drill-down {@code vellum-rcp-history-browser.md}). */
final public class Hashes {

    private Hashes() {
    }

    /** The first 10 characters of a hash/version id, for display; the full value stays the identity. */
    public static String shortHash(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 10 ? value : value.substring(0, 10);
    }
}
