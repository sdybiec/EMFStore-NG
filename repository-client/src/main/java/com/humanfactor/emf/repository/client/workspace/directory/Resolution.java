package com.humanfactor.emf.repository.client.workspace.directory;

/** A resolver's decision for one {@link Collision} (offline-client spec §6.5.6). */
public record Resolution(Kind kind, String newName) {
    public enum Kind { SKIP, RENAME, REPLACE, MERGE }
    public static Resolution skip()          { return new Resolution(Kind.SKIP, null); }
    public static Resolution rename(String n) { return new Resolution(Kind.RENAME, n); }
    public static Resolution replace()        { return new Resolution(Kind.REPLACE, null); }
    public static Resolution merge()          { return new Resolution(Kind.MERGE, null); }
}
