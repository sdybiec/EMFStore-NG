package com.humanfactor.emf.repository.it.cambium;

import com.humanfactor.emf.repository.cambium.CambiumContentTypeHandler;
import com.humanfactor.emf.repository.cambium.ModelUpgrader;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.MetamodelRegistry;
import com.humanfactor.emf.repository.clientkit.mapping.ContentType;
import com.humanfactor.emf.repository.clientkit.mapping.ContentTypeHandler;
import com.humanfactor.emf.repository.clientkit.testkit.ContentTypeHandlerContract;
import com.humanfactor.emf.repository.migration.AttributeRenameMigration;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

/**
 * The Cambium handler under the neutral {@link ContentTypeHandlerContract} (ADR 0014 phase 6) — the one family in the
 * tree with a version axis, and therefore the only run that exercises the upgrade laws from the proposing side.
 *
 * <p>The fixture is the shape Cambium is designed around and the shape ADR 0014 exists for: <b>one stable nsURI, two
 * versions</b>. {@code v=1} declares {@code Book.title} and {@code v=2} declares {@code Book.name}; the workbench holds
 * {@code v=2}, so a model stamped {@code v=1} is resolvable (this process can read it) <em>and</em> has an upgrade
 * proposed (it is not at the version the workbench speaks) — the pair of answers no other family gives, and the pair
 * the resolve/fetch/register trio alone cannot express.
 *
 * <p>{@link CambiumUpgradeOnCheckoutOverHttpTest} drives the same handler through the real checkout flow over HTTP;
 * this pins it against the laws every handler shares.
 */
class CambiumContentTypeHandlerConformanceTest extends ContentTypeHandlerContract {

    private static final String NS = "http://example.org/lib";

    private final EmfModelMapper mapper = new EmfModelMapper();
    private final EPackage v1 = library("title");
    private final EPackage v2 = library("name");
    private final MetamodelRegistry registry = new MetamodelRegistry().register(v2);
    private final CambiumContentTypeHandler handler = new CambiumContentTypeHandler(
            registry, version("2"), this::metamodelFor, mapper, renameUpgrader());

    @Override
    protected ContentTypeHandler handler() {
        return handler;
    }

    /** The version this workbench is at — the ordinary case, for which no upgrade is proposed. */
    @Override
    protected ContentType ownContentType() {
        return version("2");
    }

    /** Cambium distributes an {@code .ecore} like EMF does, but per version — hence the version-aware key. */
    @Override
    protected Optional<ContentType> withBackingArtifact() {
        return Optional.of(version("2"));
    }

    /** A model written at {@code v=1}, which this workbench reads but would rather have at {@code v=2}. */
    @Override
    protected Optional<Upgradable> upgradable() {
        InMemoryProject state = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("book"), "Book");
        book.setAttribute("title", "EMF");
        state.addElement(book);
        return Optional.of(new Upgradable(state, version("1")));
    }

    /** {@code cambium:<NS>; pkg=…; v=<v>} — the stable nsURI in the identifier, the version in a parameter. */
    static ContentType version(String v) {
        return ContentType.of(ContentType.SCHEME_CAMBIUM, NS, Map.of("pkg", "org.example.lib", "v", v));
    }

    /** The metamodel this process holds at a given content-type's version; empty for any other version. */
    private Optional<EPackage> metamodelFor(ContentType contentType) {
        return contentType.param("v").map(v -> switch (v) {
            case "1" -> v1;
            case "2" -> v2;
            default -> null;
        });
    }

    /** A one-class metamodel {@code Book { <attr> : EString }} at the <em>same</em> nsURI for every version. */
    private static EPackage library(String attr) {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI(NS);
        lib.setNsPrefix("lib");
        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute a = f.createEAttribute();
        a.setName(attr);
        a.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(a);
        lib.getEClassifiers().add(book);
        return lib;
    }

    /**
     * A reference {@link ModelUpgrader} standing in for Cambium's evolution runtime: loads the source XMI under
     * {@code v=1}, renames {@code title → name}, re-serializes under {@code v=2}. Byte-stream in, byte-stream out,
     * exactly the seam Cambium fills in production.
     */
    private ModelUpgrader renameUpgrader() {
        return (source, sourceCt, targetCt) -> {
            ResourceSet in = mapper.newResourceSet(v1);
            XMIResource loaded =
                    mapper.loadXmi(in, URI.createURI(sourceCt), new String(source, StandardCharsets.UTF_8));
            Project renamed = new AttributeRenameMigration("title", "name").migrate(mapper.toProject(loaded));
            ResourceSet out = mapper.newResourceSet(v2);
            XMIResource upgraded = mapper.toResource(renamed, v2, out, URI.createURI(targetCt));
            return mapper.toXmi(upgraded).getBytes(StandardCharsets.UTF_8);
        };
    }
}
