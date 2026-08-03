package com.humanfactor.emf.repository.migration;

import com.humanfactor.emf.repository.model.Project;

/**
 * Metamodel-migration strategy (spec §13.4): upgrades a project state to a newer
 * metamodel version. The default flow re-baselines the migrated state.
 *
 * <p>The production binding is <b>Cambium</b>: {@code migrate} wraps Cambium's
 * {@code UpgradingResourceSet} (transparent on-load upgrade) or {@code BatchUpgradeCli}
 * (bulk). This SPI keeps the engine EMF-independent; the Cambium binding implements it.
 */
public interface MigrationStrategy {

    /** Returns the migrated (upgraded) project state. Must not mutate the input. */
    Project migrate(Project state);
}
