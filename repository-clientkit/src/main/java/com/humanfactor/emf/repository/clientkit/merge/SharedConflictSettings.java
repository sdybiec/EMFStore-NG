package com.humanfactor.emf.repository.clientkit.merge;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.workspace.settings.SettingsFacade;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.security.Role;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.StringJoiner;

/**
 * The migration the reserved settings model offers: <em>"Share these conflict settings with the project"</em>
 * (design note {@code docs/design/reserved-settings-model.md}, "Migration"). Headless, so a host shows it and this
 * decides it.
 *
 * <p><b>Nothing moves automatically.</b> Today's settings are per installation and may differ between users; an
 * automatic import would let whoever opens the project first decide for everyone, silently. So this only ever
 * <em>offers</em>, and only to an {@code ADMIN} — the one role whose push of the result the server accepts.
 *
 * <p><b>What it offers is what this installation would add, never what it would overwrite.</b> The blanket policy,
 * when the project names none or a different one; and a rule for each workspace join whose feature the project has
 * no rule for yet. A rule the project already has is a decision someone made for everyone, so changing it is an
 * edit an {@code ADMIN} makes on purpose, not a side effect of sharing their own defaults. Local preferences stay
 * the fallback for projects with no settings, so a user who never shares sees no change.
 */
public final class SharedConflictSettings {

    /**
     * What sharing would record: the policy to set (empty to leave the project's as it is) and the joins to add as
     * rules. Never empty as a whole — an offer with nothing in it is not made.
     */
    public record Offer(Optional<ConflictPolicy> policy, Map<String, RegisterJoin> joins) {
        public Offer {
            Objects.requireNonNull(policy, "policy");
            joins = Map.copyOf(joins);
        }

        /** One line per change, for the confirmation a host shows before anything is recorded. */
        public String describe() {
            StringJoiner lines = new StringJoiner("\n");
            policy.ifPresent(p -> lines.add("Resolve conflicts: " + p.label()));
            joins.forEach((feature, join) -> lines.add("Converge '" + feature + "': " + join.label()));
            return lines.toString();
        }
    }

    private SharedConflictSettings() {
    }

    /**
     * The offer for one project, or empty when none should be made: the user is not an {@code ADMIN}, or the project
     * already says everything this installation would add.
     *
     * @param role       the user's role on the project, or {@code null} when it is not known — which offers nothing
     * @param committed  the project's committed settings, as a merge would read them
     * @param local      this installation's effective policy for the project
     * @param localJoins this installation's workspace-wide join declarations
     */
    public static Optional<Offer> offer(Role role, Optional<ProjectSettings> committed, ConflictPolicy local,
                                        Map<String, RegisterJoin> localJoins) {
        if (role != Role.ADMIN) {
            return Optional.empty();
        }
        Optional<String> committedPolicy = committed.flatMap(ProjectSettings::policy);
        Optional<ConflictPolicy> policy = committedPolicy.isPresent() && committedPolicy.get().equals(local.name())
                ? Optional.empty() : Optional.of(local);
        Map<String, RegisterJoin> joins = new LinkedHashMap<>();
        localJoins.forEach((feature, join) -> {
            boolean ruled = committed.flatMap(s -> s.ruleFor(feature)).isPresent();
            if (!ruled && feature != null && !feature.isBlank()) {
                joins.put(feature, join);
            }
        });
        // A project with no settings at all, and an installation on the default ASK with no joins, would share
        // nothing but a root restating the default: not worth an ADMIN's push, so not offered.
        boolean onlyRestatesTheDefault = committed.isEmpty() && local == ConflictPolicy.ASK && joins.isEmpty();
        if ((policy.isEmpty() && joins.isEmpty()) || onlyRestatesTheDefault) {
            return Optional.empty();
        }
        return Optional.of(new Offer(policy, joins));
    }

    /**
     * Records {@code offer} in {@code space} as <b>one</b> pending change, on the model thread. It is shared when the
     * user next pushes, and it needs {@code ADMIN} to land; until then it is a local edit like any other, and a merge
     * does not use it.
     */
    public static void share(ProjectSpace space, Offer offer) {
        SettingsFacade settings = new SettingsFacade(space);
        space.onModelThread(() -> {
            space.beginComposite();
            try {
                offer.policy().ifPresent(p -> settings.setConflictPolicy(p.name()));
                offer.joins().forEach((feature, join) -> settings.addRule(feature, null, null, join.name()));
            } finally {
                space.endComposite();
            }
            return null;
        });
    }
}
