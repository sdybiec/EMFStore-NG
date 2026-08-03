package com.humanfactor.emf.repository.client;

import com.humanfactor.emf.repository.version.VersionId;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Small text sidecar recording a {@link ProjectSpace}'s identity and base version,
 * stored alongside the durable pending log (spec §14.2). Format: two lines —
 * {@code projectId} and {@code baseVersion} (empty line = no base version yet).
 */
final class Header {

    final String projectId;
    final VersionId baseVersion;

    private Header(String projectId, VersionId baseVersion) {
        this.projectId = projectId;
        this.baseVersion = baseVersion;
    }

    static void write(Path file, String projectId, VersionId baseVersion) throws IOException {
        String base = baseVersion == null ? "" : baseVersion.value();
        Files.write(file, List.of(projectId, base), StandardCharsets.UTF_8);
    }

    static Header read(Path file) throws IOException {
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        String projectId = lines.isEmpty() ? "" : lines.get(0);
        String base = lines.size() > 1 ? lines.get(1) : "";
        VersionId baseVersion = base.isEmpty() ? null : VersionId.of(base);
        return new Header(projectId, baseVersion);
    }
}
