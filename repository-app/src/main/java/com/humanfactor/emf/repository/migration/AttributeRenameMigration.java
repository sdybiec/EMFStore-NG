package com.humanfactor.emf.repository.migration;

import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

/**
 * A worked example migration (mirrors Appendix B's rename): renames an attribute
 * {@code from} → {@code to} on every element that has it. Demonstrates the
 * {@link MigrationStrategy} SPI; production migrations are authored as Cambium migrators.
 */
public final class AttributeRenameMigration implements MigrationStrategy {

    private final String from;
    private final String to;

    public AttributeRenameMigration(String from, String to) {
        this.from = from;
        this.to = to;
    }

    @Override
    public Project migrate(Project state) {
        Project migrated = state.copy();
        for (ModelElementId id : migrated.elementIds()) {
            ModelElement element = migrated.element(id);
            Object value = element.getAttribute(from);
            if (value != null) {
                element.setAttribute(from, null);
                element.setAttribute(to, value);
            }
        }
        return migrated;
    }
}
