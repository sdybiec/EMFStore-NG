package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfSettings;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.ResourcePerModelMapper.ProjectLayout;
import com.humanfactor.emf.repository.clientkit.merge.ConflictPolicy;
import com.humanfactor.emf.repository.clientkit.merge.RegisterJoin;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.model.settings.ProjectSettings;
import com.humanfactor.emf.repository.model.settings.Settings;
import com.humanfactor.emf.repository.model.settings.SettingsEdits;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EEnumLiteral;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The spike for <a href="../../../../../../../../docs/design/reserved-settings-model.md">the reserved settings model
 * design note</a>, at the EMF edge: verification steps 1 and 9.
 *
 * <p>Step 1 asks that {@code settings.ecore} load and that every operation in the note's algebra table apply and
 * reverse. Applying and reversing is the core's ({@code ProjectSettingsTest}); what only EMF can show is that the
 * metamodel describes exactly what the core writes, literal for literal, and that a project's settings survive the
 * per-model mapping into their own resource and back. Step 9 asks what an EMF client that does not know the
 * settings package does with a project that has them; {@link #stepNine_whatAClientWithoutTheSettingsModelDoes}
 * records the answer.
 */
class ReservedSettingsSpikeTest {

    private static final String CATALOG_NS = "http://www.humanfactor.com/Catalog/1.0.0";
    private static final ModelElementId ROOT = ModelElementId.fromString("structure:root");
    private static final ModelElementId GRIMM = ModelElementId.fromString("model-grimm");
    private static final ModelElementId LIB = ModelElementId.fromString("grimm-lib");
    private static final ModelElementId JACOB = ModelElementId.fromString("grimm-jacob");
    private static final ModelElementId TALES = ModelElementId.fromString("grimm-tales");

    private EmfModelMapper mapper;
    private ResourceSet rs;
    private EPackage structurePkg;
    private EPackage catalogPkg;
    private final ResourcePerModelMapper perModel = new ResourcePerModelMapper();

    @BeforeEach
    void metamodels() throws Exception {
        mapper = new EmfModelMapper();
        rs = mapper.newResourceSet();
        structurePkg = mapper.loadMetamodel(rs, ecore("structure.ecore")).get(0);
        catalogPkg = mapper.loadMetamodel(rs, ecore("catalog.ecore")).get(0);
    }

    @Test
    void stepOne_theShippedMetamodelDescribesExactlyWhatTheCoreWrites() {
        EPackage pkg = EmfSettings.ePackage();
        assertEquals(Settings.NS_URI, pkg.getNsURI());

        EClass root = (EClass) pkg.getEClassifier(Settings.PROJECT_SETTINGS);
        EClass rule = (EClass) pkg.getEClassifier(Settings.FEATURE_RULE);
        assertNotNull(root);
        assertNotNull(rule);
        assertEquals(List.of(Settings.SCHEMA_VERSION, Settings.CONFLICT_POLICY, Settings.RULES), names(root));
        assertEquals(List.of(Settings.FEATURE, Settings.ORDER, Settings.KEY, Settings.JOIN), names(rule));
        EReference rules = (EReference) root.getEStructuralFeature(Settings.RULES);
        assertTrue(rules.isContainment() && rules.isMany() && rules.getEReferenceType() == rule);

        assertEquals(Settings.CONFLICT_POLICIES, literals(root, Settings.CONFLICT_POLICY));
        assertEquals(Settings.ORDER_RULES, literals(rule, Settings.ORDER));
        assertEquals(Settings.JOIN_KINDS, literals(rule, Settings.JOIN));
        // "Why the enums mirror the kit": reading the model is a lookup, not a translation.
        assertEquals(Arrays.stream(ConflictPolicy.values()).map(Enum::name).toList(), Settings.CONFLICT_POLICIES);
        assertEquals(Arrays.stream(RegisterJoin.values()).map(Enum::name).toList(), Settings.JOIN_KINDS);

        // Every enum attribute is unsettable, or an explicit first literal would read back as "not set".
        for (String f : List.of(Settings.CONFLICT_POLICY, Settings.ORDER, Settings.JOIN)) {
            EAttribute attribute = (EAttribute) (root.getEStructuralFeature(f) != null
                    ? root.getEStructuralFeature(f) : rule.getEStructuralFeature(f));
            assertTrue(attribute.isUnsettable(), f + " must be unsettable");
        }
    }

    @Test
    void stepOne_settingsRoundTripThroughTheirOwnResourceAfterEveryEdit(@TempDir Path dir) throws Exception {
        InMemoryProject project = library();
        List<Function<Project, AbstractOperation>> edits = List.of(
                p -> SettingsEdits.setConflictPolicy(p, "ASK"),     // the first literal: the unsettable case
                p -> SettingsEdits.addRule(p, "books", "SIGNIFICANT", "isbn", null),
                p -> SettingsEdits.addRule(p, "priority", null, null, "MAX"),
                p -> SettingsEdits.setRuleAspect(p, ruleFor(p, "books"), Settings.KEY, "title"),
                p -> SettingsEdits.removeRule(p, ruleFor(p, "priority")));
        int round = 0;
        for (Function<Project, AbstractOperation> edit : edits) {
            edit.apply(project).apply(project);
            Path at = Files.createDirectory(dir.resolve("round-" + round++));
            Project restored = writeAndReadBack(project, at);
            assertEquals(ProjectSettings.read(project), ProjectSettings.read(restored), "after edit " + round);
            assertEquals("Fairy Tales", restored.element(TALES).getAttribute("title"), "domain content too");
        }
    }

    @Test
    void theSettingsLandInProjectSettingsBesideTheStructure() {
        InMemoryProject project = library();
        SettingsEdits.addRule(project, "books", null, "isbn", null).apply(project);
        URI base = URI.createURI("vellum:/library");

        ProjectLayout layout = perModel.write(project, rs, structurePkg, base);
        assertEquals(URI.createURI("vellum:/library/project.settings"), layout.settingsUri());
        String settings = perModel.serialize(rs, layout).get(layout.settingsUri());
        assertTrue(settings.contains("settings:root") && settings.contains("isbn"), settings);
        String structure = perModel.serialize(rs, layout).get(layout.structureUri());
        assertFalse(structure.contains("isbn"), "the rules are in their own resource, not the structure's");

        Project plain = library();
        assertEquals(null, perModel.write(plain, mapper.newResourceSet(structurePkg, catalogPkg), structurePkg, base)
                .settingsUri(), "a project without settings gets no settings resource");
    }

    @Test
    void theDomainOnlyViewHasNoSettingsSoTheEditorAndExportStillMapIt() {
        InMemoryProject project = library();
        SettingsEdits.addRule(project, "books", null, "isbn", null).apply(project);

        Project domain = EmfModelMapper.domainOnly(project);
        for (ModelElementId id : domain.elementIds()) {
            assertFalse(Settings.isSettingsId(id), "domainOnly kept " + id);
        }
        Resource mapped = mapper.toResource(domain, catalogPkg, mapper.newResourceSet(catalogPkg),
                URI.createURI("vellum:/grimm.xmi"));
        assertEquals(1, mapped.getContents().size());

        // A project with settings and no structure at all used to come back unchanged; it is stripped as well.
        InMemoryProject unstructured = new InMemoryProject();
        unstructured.addElement(ModelElement.create(LIB, "Library"));
        SettingsEdits.setConflictPolicy(unstructured, "KEEP_THEIRS").apply(unstructured);
        assertFalse(EmfModelMapper.domainOnly(unstructured).contains(Settings.SETTINGS_ROOT));
    }

    /**
     * Step 9, recorded rather than wished for: what an EMF client that does not know the settings package does with
     * a project that has settings. Before this change, {@code domainOnly} returned a project without structure
     * untouched, so its editor mapped the whole project — settings included — under the domain metamodel. That is
     * the call made here, on the same project, and it refuses: the settings types are in no domain package. So an
     * older client's editor, export and history view fail on such a project; they do not silently drop or corrupt
     * the settings. An older client's sync is unaffected, because the operation layer is metamodel-agnostic.
     */
    @Test
    void stepNine_whatAClientWithoutTheSettingsModelDoes() {
        InMemoryProject unstructured = new InMemoryProject();
        unstructured.addElement(ModelElement.create(LIB, "Library"));
        SettingsEdits.setConflictPolicy(unstructured, "KEEP_THEIRS").apply(unstructured);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, () ->
                mapper.toResource(unstructured, catalogPkg, mapper.newResourceSet(catalogPkg),
                        URI.createURI("vellum:/old-client.xmi")));
        assertTrue(refused.getMessage().contains(Settings.PROJECT_SETTINGS), refused.getMessage());
    }

    // ---- fixture ---------------------------------------------------------------

    /** Writes the project under {@code dir} as files, and reads it back from its structure resource alone. */
    private Project writeAndReadBack(Project project, Path dir) throws Exception {
        URI base = URI.createFileURI(dir.toAbsolutePath().toString());
        ResourceSet out = mapper.newResourceSet(structurePkg, catalogPkg);
        ProjectLayout layout = perModel.write(project, out, structurePkg, base);
        for (URI uri : layout.instanceUris()) {
            out.getResource(uri, false).save(Map.of());
        }
        // A fresh resource set with the domain and structure packages only: the settings package is the mapper's
        // to register, which is the precedent this model was asked not to repeat.
        ResourceSet in = mapper.newResourceSet(structurePkg, catalogPkg);
        assertEquals(null, in.getPackageRegistry().get(Settings.NS_URI));
        return perModel.read(in, layout.structureUri());
    }

    private static ModelElementId ruleFor(Project p, String feature) {
        return ProjectSettings.read(p).orElseThrow().ruleFor(feature).orElseThrow().id();
    }

    /** One catalog model, Grimm, at the structure root. */
    private static InMemoryProject library() {
        InMemoryProject p = new InMemoryProject();
        ModelElement root = ModelElement.create(ROOT, "ProjectStructure");
        root.setAttribute("name", "/");
        root.setAttribute("schemaVersion", "1.0.0");
        p.addElement(root);
        ModelElement model = ModelElement.create(GRIMM, "Model");
        model.setAttribute("name", "Grimm");
        model.setAttribute("metamodelNsUri", CATALOG_NS);
        model.references("container").add(ROOT);
        model.references("root").add(LIB);
        p.addElement(model);
        ModelElement library = ModelElement.create(LIB, "Library");
        library.setAttribute("name", "Grimm Library");
        library.references("writers").add(JACOB);
        library.references("books").add(TALES);
        p.addElement(library);
        ModelElement writer = ModelElement.create(JACOB, "Writer");
        writer.setAttribute("name", "Jacob Grimm");
        p.addElement(writer);
        ModelElement book = ModelElement.create(TALES, "Book");
        book.setAttribute("title", "Fairy Tales");
        book.references("author").add(JACOB);
        p.addElement(book);
        return p;
    }

    private static List<String> names(EClass eClass) {
        return eClass.getEStructuralFeatures().stream().map(f -> f.getName()).toList();
    }

    private static List<String> literals(EClass eClass, String feature) {
        EEnum type = (EEnum) eClass.getEStructuralFeature(feature).getEType();
        return type.getELiterals().stream().map(EEnumLiteral::getName).toList();
    }

    private static URI ecore(String name) throws Exception {
        return URI.createFileURI(Path.of(ReservedSettingsSpikeTest.class.getResource("/models/" + name)
                .toURI()).toAbsolutePath().toString());
    }
}
