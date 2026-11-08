package com.vellum.rcp.ui.changetree;

/**
 * The handful of display choices the change tree reads, as a seam the host supplies.
 *
 * <h2>Why this interface exists at all</h2>
 * The change tree used to read {@code VellumPreferences} directly — six calls across two classes, for the name
 * display mode, the type-icon flag, the remembered filter and the auto-expand limit. That is fine for a widget
 * that only ever appears in one application and is the one thing that stopped it being reusable: an RCP host
 * adopting this widget would have been adopting the Vellum Workbench's preference store, its preference page
 * identifiers and its defaults along with it.
 *
 * <p>So the widget now asks an interface, and the workbench binds that interface to its preferences. Behaviour
 * in the workbench is unchanged — this is a seam, not a policy change — and a host that has no preferences of
 * its own gets {@link #defaults()} and a tree that works.
 *
 * <h2>Why a remembered filter is a setter here and not state the widget keeps</h2>
 * Because remembering it is the <em>host's</em> decision and the widget cannot make it. The workbench honours
 * "remember filter" as a preference, so its binding writes through or discards; {@link #defaults()} discards.
 * A widget that kept the string itself would remember it for the lifetime of one tree and lose it on reopen,
 * which is neither of the two behaviours anybody wants.
 */
public interface ChangeTreeSettings {

    /** Render a changed element by its name alone. */
    String NAME_DISPLAY_NAME = "name";

    /** Render it by its id alone. */
    String NAME_DISPLAY_ID = "id";

    /** Render the name with the id beside it. */
    String NAME_DISPLAY_BOTH = "both";

    /** One of the three {@code NAME_DISPLAY_*} constants; anything else is read as the name. */
    String nameDisplay();

    /** Whether a row carries an icon derived from its element's type. */
    boolean showTypeIcons();

    /** Expand the tree automatically when it has no more roots than this. */
    int autoExpandLimit();

    /** The filter text to restore when a tree opens, or {@code ""} for none. */
    String lastFilter();

    /** Remember {@code text} as the filter to restore, if this host remembers filters at all. */
    void rememberFilter(String text);

    /**
     * Names, no type icons, expand up to twenty roots, and no remembered filter.
     *
     * <p>Chosen to be the behaviour a host gets when it supplies nothing, not to mirror the workbench's
     * defaults — those live in the workbench's own preference initializer and are free to differ.
     */
    static ChangeTreeSettings defaults() {
        return new ChangeTreeSettings() {
            @Override public String nameDisplay() {
                return NAME_DISPLAY_NAME;
            }

            @Override public boolean showTypeIcons() {
                return false;
            }

            @Override public int autoExpandLimit() {
                return 20;
            }

            @Override public String lastFilter() {
                return "";
            }

            @Override public void rememberFilter(String text) {
                // A host that supplied no settings has nowhere to remember it, and pretending otherwise would
                // remember it for one tree and lose it on reopen.
            }
        };
    }
}
