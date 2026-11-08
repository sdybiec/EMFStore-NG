package com.vellum.workbench.ui.preferences;

import com.vellum.rcp.ui.changetree.ChangeTreeSettings;

/**
 * The workbench's binding of {@link ChangeTreeSettings} to {@link VellumPreferences}.
 *
 * <h2>Why this class is three lines per method and still worth having</h2>
 * The change tree read these preferences directly until ADR 0020 tier 2, which is what kept it inside the
 * workbench: a reusable widget that reads a named preference store brings that store's identifiers and defaults
 * with it. The widget now asks an interface and this is the only place that knows the answers come from
 * preferences.
 *
 * <p>Behaviour in the workbench is <b>unchanged</b> by the move, which is the point — every method here reads
 * exactly the preference the widget used to read, including {@code rememberFilter} writing through
 * {@code setChangeLastFilter}, whose own no-op-unless-opted-in behaviour stays where it already was.
 *
 * <p>The constants are the kit's rather than the workbench's, and the preference values are compared against
 * them directly because the two sets have always been the same three strings. If they ever diverge, this class
 * is the place that maps between them and the compile error will land here, which is the right place for it.
 */
public final class PreferredChangeTreeSettings implements ChangeTreeSettings {

    @Override
    public String nameDisplay() {
        return VellumPreferences.getChangeNameDisplay();
    }

    @Override
    public boolean showTypeIcons() {
        return VellumPreferences.isChangeShowTypeIcons();
    }

    @Override
    public int autoExpandLimit() {
        return VellumPreferences.getChangeAutoExpandLimit();
    }

    @Override
    public String lastFilter() {
        return VellumPreferences.getChangeLastFilter();
    }

    @Override
    public void rememberFilter(String text) {
        VellumPreferences.setChangeLastFilter(text); // no-op unless "remember filter" is on
    }
}
