package com.humanfactor.emf.repository.version;

import java.io.Serializable;

/**
 * A named line of versions in a project history (spec §4.3, §6.2). Its {@code head}
 * advances as versions are committed to it.
 */
public final class Branch implements Serializable {

    private static final long serialVersionUID = 1L;

    /** The default branch a shared project starts on. */
    public static final String DEFAULT = "trunk";

    private final String name;
    private VersionId head;

    public Branch(String name, VersionId head) {
        this.name = name;
        this.head = head;
    }

    public String name() {
        return name;
    }

    public VersionId head() {
        return head;
    }

    public void setHead(VersionId head) {
        this.head = head;
    }

    @Override
    public String toString() {
        return "Branch(" + name + " -> " + head + ")";
    }
}
