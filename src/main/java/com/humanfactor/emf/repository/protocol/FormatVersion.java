package com.humanfactor.emf.repository.protocol;

/**
 * Version of the wire protocol and stored formats (spec §14.3), distinct from model
 * metamodel evolution (§13). Same major = compatible; higher minor = additive.
 */
public record FormatVersion(int major, int minor) implements Comparable<FormatVersion> {

    public static FormatVersion of(int major, int minor) {
        return new FormatVersion(major, minor);
    }

    @Override
    public int compareTo(FormatVersion other) {
        int byMajor = Integer.compare(major, other.major);
        return byMajor != 0 ? byMajor : Integer.compare(minor, other.minor);
    }

    @Override
    public String toString() {
        return major + "." + minor;
    }
}
