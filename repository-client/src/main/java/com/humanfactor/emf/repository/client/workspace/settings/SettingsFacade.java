package com.humanfactor.emf.repository.client.workspace.settings;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import java.util.List;
import java.util.Optional;

/**
 * A project's conflict settings, as the client edits them — the settings counterpart of {@code DirectoryFacade}
 * (design note {@code docs/design/reserved-settings-model.md}).
 *
 * <p>Every edit is an ordinary operation, applied to the working copy and recorded as pending like any other, so
 * it works offline and is pushed with everything else. Two things set it apart, and both are the server's to
 * enforce rather than this class's:
 * <ul>
 *   <li><b>A push that carries one needs {@code ADMIN}.</b> A {@code WRITE}-only user can record the edit, and the
 *       whole commit is refused when it is pushed — so a host should show the settings read-only to such a user
 *       rather than let them build a change that cannot land.</li>
 *   <li><b>A broken rule is refused at commit,</b> by the settings' invariants: two rules for one feature, a join
 *       with an order or key. The edits here check only what a single call can get wrong on its own (an unknown
 *       literal), so that a rule which is fine alone and clashes only after a rebase is refused where it clashes.</li>
 * </ul>
 *
 * <p>And an edit takes effect only once it is committed. {@link #current()} shows the working copy, pending edits
 * included, which is what an editor displays; {@link #committed()} is what every merge of this project actually
 * uses, so a local, unpushed change to the policy never decides how its own sync resolves.
 */
public final class SettingsFacade {

    private final ProjectSpace space;

    public SettingsFacade(ProjectSpace space) {
        this.space = space;
    }

    /** The settings in the working copy, pending edits included; empty when the project has none. */
    public Optional<ProjectSettings> current() {
        return ProjectSettings.read(space.project());
    }

    /** The settings as committed at this workspace's base: the working copy without its pending edits. */
    public Optional<ProjectSettings> committed() {
        return ProjectSettings.atIncomingHead(space.project(), space.pendingOperations(), List.of());
    }

    /** Sets (or, with {@code null}, unsets) the project's blanket conflict policy. */
    public void setConflictPolicy(String policy) {
        applyRecord(SettingsEdits.setConflictPolicy(space.project(), policy));
    }

    /** Adds a rule for {@code feature}; returns its id. Any of {@code order}, {@code key}, {@code join} may be null. */
    public ModelElementId addRule(String feature, String order, String key, String join) {
        AbstractOperation op = SettingsEdits.addRule(space.project(), feature, order, key, join);
        applyRecord(op);
        return current().flatMap(s -> s.rules().stream()
                        .filter(r -> feature.equals(r.feature()))
                        .reduce((first, last) -> last))
                .map(ProjectSettings.FeatureRule::id)
                .orElseThrow();
    }

    /** Sets (or, with {@code null}, unsets) one aspect of a rule: {@code order}, {@code key} or {@code join}. */
    public void setRuleAspect(ModelElementId rule, String aspect, String value) {
        applyRecord(SettingsEdits.setRuleAspect(space.project(), rule, aspect, value));
    }

    /** Removes a rule. */
    public void removeRule(ModelElementId rule) {
        applyRecord(SettingsEdits.removeRule(space.project(), rule));
    }

    private void applyRecord(AbstractOperation op) {
        op.apply(space.project());
        space.record(op);
    }
}
