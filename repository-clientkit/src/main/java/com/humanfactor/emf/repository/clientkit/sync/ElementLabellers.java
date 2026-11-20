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
    public static void install(ElementLabeller labeller) {
        installed = labeller;
    }

    /** The installed labeller, or {@code null}. */
    public static ElementLabeller current() {
        return installed;
    }
}
