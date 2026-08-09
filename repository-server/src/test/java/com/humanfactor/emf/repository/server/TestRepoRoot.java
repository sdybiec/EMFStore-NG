package com.humanfactor.emf.repository.server;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Resolves the repository root for tests that assert on repo-level files (the OpenAPI specs under
 * {@code deploy/}, the reactor {@code pom.xml}, the CI workflows under {@code .github/}). Under the ADR 0001
 * Maven reactor, surefire runs each module with its <em>module</em> directory as the working directory
 * ({@code repository-app/}, not the repo root), so a bare {@code Path.of("deploy/…")} no longer resolves. This
 * walks up from the working directory to the nearest ancestor containing a {@code .git} directory — the repo
 * root — so those assertions are working-directory-independent.
 */
public final class TestRepoRoot {

    private TestRepoRoot() {
    }

    /** The repository root (nearest ancestor of the working directory that contains a {@code .git} entry). */
    public static Path get() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path p = dir; p != null; p = p.getParent()) {
            if (Files.exists(p.resolve(".git"))) {
                return p;
            }
        }
        return dir; // not in a git checkout — fall back to the working directory
    }
}
