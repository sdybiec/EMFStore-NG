package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.model.settings.Settings;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;

/**
 * The reserved settings model's metamodel, {@code settings.ecore}, as shipped in this jar (design note
 * {@code docs/design/reserved-settings-model.md}, "What it changes at the EMF edge").
 *
 * <p>Shipped in a main jar rather than left to callers, because the structure model's precedent is the one the
 * note says not to repeat: {@code structure.ecore} exists only in test resources and {@link ResourcePerModelMapper}
 * assumes the caller registers it. A project's settings are the project's, so every EMF client that maps the
 * project must be able to describe them, and the mappers here register this package themselves when a project
 * carries settings.
 *
 * <p>The EMF-free core names the same shape by string ({@link Settings}); {@code SettingsEcoreTest} holds the two
 * in step, literal for literal.
 */
public final class EmfSettings {

    /** Where {@code settings.ecore} lives on this jar's classpath, beside this class. */
    public static final String RESOURCE = "settings.ecore";

    /** The settings resource's file name, beside {@code project.structure}. */
    public static final String SETTINGS_RESOURCE = "project.settings";

    private static volatile EPackage loaded;

    private EmfSettings() {
    }

    /** The settings {@link EPackage}, loaded once from this jar. */
    public static EPackage ePackage() {
        EPackage pkg = loaded;
        if (pkg == null) {
            synchronized (EmfSettings.class) {
                pkg = loaded;
                if (pkg == null) {
                    pkg = load();
                    loaded = pkg;
                }
            }
        }
        return pkg;
    }

    /** Registers the settings package in {@code resourceSet} if it is not there yet, and returns it. */
    public static EPackage register(ResourceSet resourceSet) {
        Object present = resourceSet.getPackageRegistry().get(Settings.NS_URI);
        if (present instanceof EPackage ePackage) {
            return ePackage;
        }
        EPackage pkg = ePackage();
        resourceSet.getPackageRegistry().put(Settings.NS_URI, pkg);
        return pkg;
    }

    private static EPackage load() {
        ResourceSet own = new ResourceSetImpl();
        own.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        Resource resource = own.createResource(URI.createURI("vellum-settings:/" + RESOURCE));
        try (InputStream in = EmfSettings.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is missing from this jar; the settings model cannot be "
                        + "described to EMF without it");
            }
            resource.load(in, Map.of());
        } catch (IOException e) {
            throw new UncheckedIOException("cannot load " + RESOURCE, e);
        }
        EPackage pkg = (EPackage) resource.getContents().get(0);
        if (!Settings.NS_URI.equals(pkg.getNsURI())) {
            throw new IllegalStateException(RESOURCE + " declares " + pkg.getNsURI() + ", not " + Settings.NS_URI);
        }
        return pkg;
    }
}
