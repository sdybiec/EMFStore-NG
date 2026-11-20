package com.humanfactor.emf.repository.clientkit.sync;

/**
 * The {@link ElementLabeller} the change trees use, installed once by the host.
 *
 * <p>A registry rather than a parameter, the same shape as the UI's {@code ElementTypeIcons}: the resolvers that need it
 * are built in a dozen places across the commit, update, merge and history surfaces, most of them with no route to a
 * metamodel's tooling, and every one of them should label alike. {@link NameResolver#forProject} and
 * {@link NameResolver#withCapturedElements} read it when they are built, so a resolver keeps the labeller it started
 * with.
 *
 * <p>A labeller that throws is treated as having no opinion, since a label must never break a tree.
 */
public final class ElementLabellers {

    private static volatile ElementLabeller installed;

    private ElementLabellers() {
    }

    /** Installs {@code labeller} for resolvers built from now on; {@code null} uninstalls. */
    public static synchronized void install(ElementLabeller labeller) {
        installed = labeller;
    }

    /** The installed labeller, or {@code null}. */
    public static ElementLabeller current() {
        return installed;
    }

    /**
     * Uninstalls {@code labeller} if it is still the installed one, and reports whether it was. For a component that
     * installed a labeller for as long as it lives: when it closes it takes away its own, and leaves alone one the host
     * installed after it.
     */
    public static synchronized boolean uninstall(ElementLabeller labeller) {
        if (labeller != null && installed == labeller) {
            installed = null;
            return true;
        }
        return false;
    }

    /**
     * Installs {@code labeller} unless one is already installed, and reports whether it did: a component that would
     * like labels must not replace the ones its host chose.
     */
    public static synchronized boolean installIfAbsent(ElementLabeller labeller) {
        if (installed == null) {
            installed = labeller;
            return true;
        }
        return false;
    }
}
