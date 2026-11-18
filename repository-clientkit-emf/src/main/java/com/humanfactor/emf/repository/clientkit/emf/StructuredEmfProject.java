package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.model.FileNodes;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * <b>A whole workbench project as a write-through model</b>: the reserved project structure in a neutral store, and
 * each metamodel's domain elements in a live {@link EmfProject} of their own (slice 1 of the shared-model work,
 * where the editor and the project space share one model).
 *
 * <h2>Why a composite</h2>
 * {@link EmfProject} holds a model in a real EMF resource, so applying an operation edits the {@code EObject}s an
 * editor displays. But a workbench project is not one EMF model. It carries Vellum's own structure (spec section 6):
 * a {@code ProjectStructure} root and the {@code Folder}, {@code Model} and {@code File} nodes under it, types no
 * domain metamodel defines; and it can hold several models, each with its own metamodel. Today an editor strips the
 * structure off a copy ({@link EmfModelMapper#domainOnly}) and edits that copy. This holds the structure where it
 * belongs and the domain where an editor can show it, in one {@link Project} whose state equals the neutral
 * project's element for element.
 *
 * <h2>Where an element lives, and why by type</h2>
 * Decided once, when the element is added, and kept until it is removed:
 * <ul>
 *   <li>the structure root, and every element whose type is one of the reserved structure types, live in the
 *       neutral store;</li>
 *   <li>an element whose type a registered metamodel declares lives in that metamodel's {@link EmfProject};</li>
 *   <li>anything else (a type no registered metamodel knows) lives in the neutral store, intact.</li>
 * </ul>
 *
 * <p>By type, not by containment, because containment is not known when the element arrives. {@code
 * DirectoryFacade.createModel} adds a {@code Model} node and only then links it to its folder, and
 * {@code EmfModelMapper.addEmptyModel} creates a model's domain root before the {@code Model} node that points at it
 * exists. {@code domainOnly} identifies structure by its container chain precisely so that a domain class named
 * {@code Model} is not mistaken for it; here that chain does not exist yet at the moment of the decision. So the
 * reserved names win: a domain element whose class is named {@code ProjectStructure}, {@code Folder}, {@code Model} or
 * {@code File} lives in the neutral store. The project stays exact (nothing is lost and its digest is unchanged), but
 * that element is not in the resource an editor shows. {@link #notInTheirModel()} names such elements rather than
 * hiding them.
 *
 * <h2>One resource per metamodel, not per {@code Model} node</h2>
 * Every model of one metamodel shares that metamodel's resource, each model's root a root of the resource. That is
 * what the reflective editor shows today, which maps the whole project's domain under one metamodel. A reference
 * from one metamodel's element to another's is not supported: each {@link EmfProject} resolves references only among
 * its own elements, so such an edge would wait for a target that never arrives there.
 *
 * <h2>Threading</h2>
 * Not synchronized, like {@link EmfProject}: an EMF model is read and written on one thread, the host's writer loop.
 */
public final class StructuredEmfProject implements Project {

    /** The types the reserved structure uses (spec section 6); an element of one always lives in the neutral store. */
    private static final Set<String> RESERVED_TYPES = Set.of("ProjectStructure", "Folder", "Model", FileNodes.TYPE);

    private final List<EPackage> metamodels;
    private final ResourceSet resourceSet;
    private final InMemoryProject structure = new InMemoryProject();
    private final Map<EPackage, EmfProject> models = new LinkedHashMap<>();
    private final Map<EPackage, XMIResource> resources = new LinkedHashMap<>();
    /** Which part each element was put in when it was added. */
    private final Map<ModelElementId, Project> where = new HashMap<>();
    /** Bumped when this composite creates a part, so a new part's own counter starting at zero cannot go unnoticed. */
    private long parts;

    /**
     * An empty structured project whose domain elements are routed among {@code metamodels}, first match first.
     * Each metamodel's resource is created on its first element, in one resource set shared by all of them.
     */
    public StructuredEmfProject(List<EPackage> metamodels) {
        this.metamodels = List.copyOf(metamodels);
        this.resourceSet = new EmfModelMapper().newResourceSet(this.metamodels.toArray(EPackage[]::new));
    }

    /** {@code project}'s state, as a structured project over {@code metamodels}. {@code project} is only read. */
    public static StructuredEmfProject of(Project project, List<EPackage> metamodels) {
        StructuredEmfProject structured = new StructuredEmfProject(metamodels);
        for (ModelElementId id : project.elementIds()) {
            structured.addElement(project.elementForReading(id).deepCopy());
        }
        return structured;
    }

    // --- what an editor needs -----------------------------------------------------------------------------------

    /** The live resource holding {@code metamodel}'s domain elements, or null when the project has none yet. */
    public XMIResource resourceFor(EPackage metamodel) {
        return resources.get(metamodel);
    }

    /** Every live model resource, one per metamodel that has elements. */
    public Collection<XMIResource> resources() {
        return List.copyOf(resources.values());
    }

    /**
     * Whether {@code candidate} is one of this project's live resources, by identity. A recorder over one of them
     * records into a project that already holds its edits, so it must not apply them again (see
     * {@link EmfProject#writesThrough}).
     */
    boolean isBackedBy(Resource candidate) {
        return resources.containsValue(candidate);
    }

    /**
     * Domain elements living outside their model's resource: neutral-stored, but of a type a registered metamodel
     * declares. Empty unless a domain class shares a reserved structure type name (see the class note), and
     * reported so that an editor showing the resource can say what it cannot show.
     */
    public List<ModelElementId> notInTheirModel() {
        List<ModelElementId> outside = new ArrayList<>();
        for (ModelElementId id : structure.elementIds()) {
            ModelElement element = structure.elementForReading(id);
            if (RESERVED_TYPES.contains(element.type()) && !isStructure(id, element) && metamodelOf(element.type()) != null) {
                outside.add(id);
            }
        }
        return outside;
    }

    /**
     * A create or delete made on one of the live models and recorded, not applied: each model brings its index up to
     * date, and the routing follows. See {@link EmfProject#observeWriteThrough}.
     */
    void observeRecorded(com.humanfactor.emf.repository.operation.AbstractOperation recorded) {
        for (EmfProject model : models.values()) {
            model.observeRecorded(recorded);
        }
        route(recorded);
    }

    private void route(com.humanfactor.emf.repository.operation.AbstractOperation recorded) {
        if (recorded instanceof com.humanfactor.emf.repository.operation.CreateDeleteOperation createDelete) {
            for (ModelElement carried : createDelete.elements()) {
                ModelElementId id = carried.id();
                where.remove(id);
                for (EmfProject model : models.values()) {
                    if (model.contains(id)) {
                        where.put(id, model);
                    }
                }
            }
        }
        for (com.humanfactor.emf.repository.operation.AbstractOperation sub : recorded.subOperations()) {
            route(sub);
        }
    }

    // --- Project ------------------------------------------------------------------------------------------------

    @Override
    public boolean contains(ModelElementId id) {
        Project part = where.get(id);
        return part != null && part.contains(id);
    }

    @Override
    public ModelElement element(ModelElementId id) {
        Project part = where.get(id);
        return part == null ? null : part.element(id);
    }

    @Override
    public ModelElement elementForReading(ModelElementId id) {
        Project part = where.get(id);
        return part == null ? null : part.elementForReading(id);
    }

    @Override
    public void addElement(ModelElement element) {
        Project part = where.get(element.id());
        if (part == null || !part.contains(element.id())) {
            part = partFor(element);
            where.put(element.id(), part);
        }
        part.addElement(element);
    }

    @Override
    public void removeElement(ModelElementId id) {
        Project part = where.remove(id);
        if (part != null) {
            part.removeElement(id);
        }
    }

    @Override
    public Iterable<ModelElementId> elementIds() {
        List<ModelElementId> ids = new ArrayList<>();
        structure.elementIds().forEach(ids::add);
        for (EmfProject model : models.values()) {
            model.elementIds().forEach(ids::add);
        }
        return ids;
    }

    /** The parts' counters summed, plus one for each part created: monotonic, since every term is. */
    @Override
    public long structuralVersion() {
        long version = structure.structuralVersion() + parts;
        for (EmfProject model : models.values()) {
            version += model.structuralVersion();
        }
        return version;
    }

    @Override
    public Project copy() {
        InMemoryProject snapshot = new InMemoryProject();
        for (ModelElementId id : elementIds()) {
            snapshot.addElement(elementForReading(id).deepCopy());
        }
        return snapshot;
    }

    // --- routing ------------------------------------------------------------------------------------------------

    private Project partFor(ModelElement element) {
        if (RESERVED_TYPES.contains(element.type()) || element.id().equals(Structure.STRUCTURE_ROOT)) {
            return structure;
        }
        EPackage metamodel = metamodelOf(element.type());
        return metamodel == null ? structure : modelOf(metamodel);
    }

    /**
     * The registered metamodel whose own packages declare {@code type}: the class's package is the metamodel or one
     * reachable from it (an external type a reference leads to). Null when none does.
     *
     * <p>Not simply the first metamodel {@link EmfTypes#resolve} answers for: that falls back to the resource set's
     * registry, which holds every metamodel here, so the first one asked would claim every type. The first version
     * of this did exactly that, and put the map's {@code Area} in the library's resource. The project stayed exact
     * (a resource holds any class the set resolves), and an editor of the library would have shown the map.
     */
    private EPackage metamodelOf(String type) {
        for (EPackage metamodel : metamodels) {
            org.eclipse.emf.ecore.EClass declared = EmfTypes.resolve(resourceSet, metamodel, type);
            if (declared != null && EmfTypes.reachable(metamodel).contains(declared.getEPackage())) {
                return metamodel;
            }
        }
        return null;
    }

    private EmfProject modelOf(EPackage metamodel) {
        EmfProject model = models.get(metamodel);
        if (model == null) {
            XMIResource resource = (XMIResource) resourceSet.createResource(
                    URI.createURI("vellum-structured:/" + Objects.requireNonNull(metamodel.getNsURI(), "nsURI")));
            model = new EmfProject(resource, metamodel);
            models.put(metamodel, model);
            resources.put(metamodel, resource);
            parts++;
        }
        return model;
    }

    /** Whether {@code element} is reserved structure: the root, or reaches it through its {@code container} chain. */
    private boolean isStructure(ModelElementId id, ModelElement element) {
        java.util.Set<ModelElementId> seen = new java.util.HashSet<>();
        ModelElementId current = id;
        ModelElement at = element;
        while (current != null && seen.add(current)) {
            if (current.equals(Structure.STRUCTURE_ROOT)) {
                return true;
            }
            List<ModelElementId> container = at == null ? List.of() : at.allReferences().getOrDefault(Structure.CONTAINER, List.of());
            current = container.isEmpty() ? null : container.get(0);
            at = current == null ? null : elementForReading(current);
        }
        return false;
    }
}
