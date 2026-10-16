package com.humanfactor.emf.repository.validation;

import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * One non-conformant commit that was <b>accepted anyway</b> — what
 * {@link ConformancePosture#FLAG} produces instead of a refusal (spec §14.1).
 *
 * <p>It names the version, because that is what makes the finding actionable: the state is in the
 * history, so a developer can resolve that version and look, and a later commit that fixes it does
 * not erase the record that it was once wrong.
 *
 * <p>It names the writer for the reason per-writer governance exists at all. "This project has 400
 * violations" is a number; "every one of them arrived from the writer that declares nothing" is a
 * diagnosis.
 *
 * @param projectId the project committed to
 * @param branchName the branch the version landed on
 * @param version the version that was appended, non-conformant
 * @param writer who committed it, with {@link WriterIdentity}'s trust caveats
 * @param violations what the validator objected to, in the order it reported them
 * @param at when it was recorded
 */
public record ConformanceFinding(String projectId, String branchName, VersionId version,
                                 WriterIdentity writer, List<Violation> violations, Instant at) {

    public ConformanceFinding {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(writer, "writer");
        Objects.requireNonNull(at, "at");
        violations = List.copyOf(violations);
    }

    /** How many things the validator objected to in this one commit. */
    public int size() {
        return violations.size();
    }
}
