package com.humanfactor.emf.repository.cambium;

/**
 * The Cambium upgrade seam (spec §13.4): upgrades a serialized EMF model from a source
 * metamodel version to a target version. Content types are the version-stamped nsURIs of
 * the "identity triangle" — {@code (nsURI, content-type, migrator)} — so the upgrader can
 * select the correct migration path from the source stamp to the target stamp.
 *
 * <p>The production binding is <b>Cambium</b> (EMF Model Evolution): its
 * {@code UpgradingResourceSet} / {@code EModelEvolutionModelUpgrader} loads {@code source}
 * under the recorded source content-type and re-serializes it under {@code target},
 * replaying the recorded metamodel-evolution steps. Keeping this as a one-method SPI lets
 * the repository stay EMF/Cambium-independent at its core (§4.1); only the binding module
 * depends on the Cambium runtime.
 */
@FunctionalInterface
public interface ModelUpgrader {

    /**
     * Upgrades {@code source} (an XMI byte stream produced under {@code sourceContentType})
     * to a byte stream valid under {@code targetContentType}.
     *
     * @param source            the serialized source model (XMI)
     * @param sourceContentType the version-stamped content type the source was written with
     * @param targetContentType the version-stamped content type to upgrade to
     * @return the upgraded model, serialized as XMI
     */
    byte[] upgrade(byte[] source, String sourceContentType, String targetContentType);
}
