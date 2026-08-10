package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.MapValue;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MapOperation;

import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * EMF {@code EMap} support at the model boundary (spec §4.1). A metamodel with a {@code String→String} map
 * (an {@code EStringToStringMapEntry}) and a {@code String→Node} <em>containment</em> map round-trips through
 * {@code toProject}/{@code toResource} and through XMI (map entries never surface as standalone elements), and
 * live EMF map edits are recorded as {@link MapOperation}s.
 */
class EmfEMapMappingTest {

    private final EmfModelMapper mapper = new EmfModelMapper();

    private EPackage pkg;
    private EClass configClass;
    private EClass nodeClass;
    private EStructuralFeature settings; // String -> String  (datatype value)
    private EStructuralFeature nodes;    // String -> Node     (containment reference value)
    private EStructuralFeature members;  // Node[*]            (plain containment; the key targets live here)
    private EStructuralFeature roles;    // Node   -> String   (non-containment EObject key, datatype value)
    private EStructuralFeature owners;   // Node   -> String   (containment EObject key, datatype value)
    private EStructuralFeature nodeName;

    @BeforeEach
    void setUp() {
        pkg = buildMetamodel();
    }

    private EPackage buildMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage p = f.createEPackage();
        p.setName("cfg");
        p.setNsURI("http://example.org/cfg-emap");
        p.setNsPrefix("cfg");

        nodeClass = f.createEClass();
        nodeClass.setName("Node");
        EAttribute nn = f.createEAttribute();
        nn.setName("label");
        nn.setEType(EcorePackage.Literals.ESTRING);
        nodeClass.getEStructuralFeatures().add(nn);
        this.nodeName = nn;

        // A custom map-entry EClass: String key -> contained Node value.
        EClass entry = f.createEClass();
        entry.setName("StringToNodeEntry");
        entry.setInstanceClassName("java.util.Map$Entry");
        EAttribute entryKey = f.createEAttribute();
        entryKey.setName("key");
        entryKey.setEType(EcorePackage.Literals.ESTRING);
        entry.getEStructuralFeatures().add(entryKey);
        EReference entryValue = f.createEReference();
        entryValue.setName("value");
        entryValue.setEType(nodeClass);
        entryValue.setContainment(true);
        entry.getEStructuralFeatures().add(entryValue);

        // A map-entry EClass with an EObject key: Node key (non-containment reference) -> String value.
        EClass roleEntry = f.createEClass();
        roleEntry.setName("NodeToStringEntry");
        roleEntry.setInstanceClassName("java.util.Map$Entry");
        EReference roleKey = f.createEReference();
        roleKey.setName("key");
        roleKey.setEType(nodeClass); // reference, not containment: the key Node lives elsewhere
        roleEntry.getEStructuralFeatures().add(roleKey);
        EAttribute roleValue = f.createEAttribute();
        roleValue.setName("value");
        roleValue.setEType(EcorePackage.Literals.ESTRING);
        roleEntry.getEStructuralFeatures().add(roleValue);

        // A map-entry EClass with a contained EObject key: Node key (containment) -> String value.
        EClass ownerEntry = f.createEClass();
        ownerEntry.setName("OwnerNodeToStringEntry");
        ownerEntry.setInstanceClassName("java.util.Map$Entry");
        EReference ownerKey = f.createEReference();
        ownerKey.setName("key");
        ownerKey.setEType(nodeClass);
        ownerKey.setContainment(true); // the key Node is contained by the entry
        ownerEntry.getEStructuralFeatures().add(ownerKey);
        EAttribute ownerValue = f.createEAttribute();
        ownerValue.setName("value");
        ownerValue.setEType(EcorePackage.Literals.ESTRING);
        ownerEntry.getEStructuralFeatures().add(ownerValue);

        configClass = f.createEClass();
        configClass.setName("Config");
        EReference s = f.createEReference();
        s.setName("settings");
        s.setEType(EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY); // built-in String->String map entry
        s.setContainment(true);
        s.setUpperBound(-1);
        configClass.getEStructuralFeatures().add(s);
        EReference nds = f.createEReference();
        nds.setName("nodes");
        nds.setEType(entry);
        nds.setContainment(true);
        nds.setUpperBound(-1);
        configClass.getEStructuralFeatures().add(nds);
        EReference mbrs = f.createEReference();
        mbrs.setName("members");
        mbrs.setEType(nodeClass);
        mbrs.setContainment(true);
        mbrs.setUpperBound(-1);
        configClass.getEStructuralFeatures().add(mbrs);
        EReference rls = f.createEReference();
        rls.setName("roles");
        rls.setEType(roleEntry);
        rls.setContainment(true);
        rls.setUpperBound(-1);
        configClass.getEStructuralFeatures().add(rls);
        EReference owns = f.createEReference();
        owns.setName("owners");
        owns.setEType(ownerEntry);
        owns.setContainment(true);
        owns.setUpperBound(-1);
        configClass.getEStructuralFeatures().add(owns);

        p.getEClassifiers().add(nodeClass);
        p.getEClassifiers().add(entry);
        p.getEClassifiers().add(roleEntry);
        p.getEClassifiers().add(ownerEntry);
        p.getEClassifiers().add(configClass);
        this.settings = s;
        this.nodes = nds;
        this.members = mbrs;
        this.roles = rls;
        this.owners = owns;
        return p;
    }

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @SuppressWarnings("unchecked")
    @Test
    void mapsRoundTripThroughProjectAndBackToEmf() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("cfg.xmi"));

        EObject config = EcoreUtil.create(configClass);
        resource.setID(config, "cfg");
        resource.getContents().add(config);
        EMap<String, String> settingsMap = (EMap<String, String>) config.eGet(settings);
        settingsMap.put("theme", "dark");
        settingsMap.put("size", "12");
        EObject node = EcoreUtil.create(nodeClass);
        resource.setID(node, "n1");
        node.eSet(nodeName, "root");
        EMap<String, EObject> nodesMap = (EMap<String, EObject>) config.eGet(nodes);
        nodesMap.put("first", node);

        // Read into a Project: the map cells are on Config; the map-entry EObjects are NOT standalone elements.
        Project project = mapper.toProject(resource);
        assertEquals(2, count(project.elementIds()), "only Config and Node — never the map entries");
        ModelElement cfg = project.element(id("cfg"));
        assertEquals(MapValue.datatype("dark"), cfg.mapValues("settings").get("theme"));
        assertEquals(MapValue.datatype("12"), cfg.mapValues("settings").get("size"));
        assertEquals(MapValue.ref(id("n1")), cfg.mapValues("nodes").get("first"));
        assertEquals("root", project.element(id("n1")).getAttribute("label"));

        // Materialize back to EMF and re-read: identical project.
        XMIResource rebuilt =
                mapper.toResource(project, pkg, mapper.newResourceSet(pkg), URI.createURI("rebuilt.xmi"));
        assertEquals(project, mapper.toProject(rebuilt));
    }

    @SuppressWarnings("unchecked")
    @Test
    void mapsSurviveanXmiRoundTrip() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("cfg.xmi"));
        EObject config = EcoreUtil.create(configClass);
        resource.setID(config, "cfg");
        resource.getContents().add(config);
        ((EMap<String, String>) config.eGet(settings)).put("theme", "dark");

        Project original = mapper.toProject(resource);
        String xmi = mapper.toXmi(resource);
        assertTrue(xmi.contains("theme"), "the map entry is serialized in the XMI");

        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(pkg), URI.createURI("cfg.xmi"), xmi);
        assertEquals(original, mapper.toProject(reloaded));
    }

    @SuppressWarnings("unchecked")
    @Test
    void liveMapEditsAreRecordedAsMapOperations() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject config = EcoreUtil.create(configClass);
        resource.getContents().add(config);                      // Create(config)
        EMap<String, String> settingsMap = (EMap<String, String>) config.eGet(settings);
        settingsMap.put("theme", "dark");                        // MapOperation put (null -> dark)
        settingsMap.put("theme", "light");                       // MapOperation update (dark -> light)
        settingsMap.removeKey("theme");                          // MapOperation remove (light -> null)

        List<MapOperation> maps = ps.pendingOperations().stream()
                .filter(o -> o instanceof MapOperation).map(o -> (MapOperation) o).toList();
        assertEquals(3, maps.size());
        assertEquals(null, maps.get(0).oldValue());
        assertEquals(MapValue.datatype("dark"), maps.get(0).newValue());
        assertEquals(MapValue.datatype("dark"), maps.get(1).oldValue());
        assertEquals(MapValue.datatype("light"), maps.get(1).newValue());
        assertEquals(MapValue.datatype("light"), maps.get(2).oldValue());
        assertEquals(null, maps.get(2).newValue());

        // Replaying every recorded op reproduces the mapped EMF state.
        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    @SuppressWarnings("unchecked")
    @Test
    void aContainmentValuedPutRecordsBothTheCreateAndTheEntry() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live2.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject config = EcoreUtil.create(configClass);
        resource.getContents().add(config);
        EObject node = EcoreUtil.create(nodeClass);
        node.eSet(nodeName, "x");
        ((EMap<String, EObject>) config.eGet(nodes)).put("first", node); // Create(node) + MapOperation put

        List<AbstractOperation> ops = ps.pendingOperations();
        assertTrue(ops.stream().anyMatch(o -> o instanceof CreateDeleteOperation cd && !cd.isDelete()
                && cd.elements().stream().anyMatch(e -> "Node".equals(e.type()))), "the value element is created");
        assertTrue(ops.stream().anyMatch(o -> o instanceof MapOperation m
                && m.featureName().equals("nodes") && m.newValue() != null && m.newValue().isReference()),
                "the entry is a reference-valued map put");

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ops) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
        assertFalse(replayed.element(config(replayed)).mapValues("nodes").isEmpty());
    }

    @SuppressWarnings("unchecked")
    @Test
    void eObjectKeyedMapRoundTripsThroughProjectXmiAndBack() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("cfg.xmi"));
        EObject config = EcoreUtil.create(configClass);
        resource.setID(config, "cfg");
        resource.getContents().add(config);

        // Two member Nodes are the map's keys (they live in the containment list, not the entries).
        EObject alice = EcoreUtil.create(nodeClass);
        alice.eSet(nodeName, "alice");
        resource.setID(alice, "n-alice");
        EObject bob = EcoreUtil.create(nodeClass);
        bob.eSet(nodeName, "bob");
        resource.setID(bob, "n-bob");
        ((List<EObject>) config.eGet(members)).add(alice);
        ((List<EObject>) config.eGet(members)).add(bob);
        EMap<EObject, String> rolesMap = (EMap<EObject, String>) config.eGet(roles);
        rolesMap.put(alice, "admin");
        rolesMap.put(bob, "guest");

        // Into a Project: the key is carried as the Node's ModelElementId, not a scalar.
        Project project = mapper.toProject(resource);
        ModelElement cfg = project.element(id("cfg"));
        assertEquals(MapValue.datatype("admin"), cfg.mapValues("roles").get(id("n-alice")));
        assertEquals(MapValue.datatype("guest"), cfg.mapValues("roles").get(id("n-bob")));
        assertEquals(3, count(project.elementIds()), "Config + two member Nodes; entries are never elements");

        // Back to EMF and re-read: identical project (the EObject key resolved to the same Node).
        XMIResource rebuilt =
                mapper.toResource(project, pkg, mapper.newResourceSet(pkg), URI.createURI("rebuilt.xmi"));
        assertEquals(project, mapper.toProject(rebuilt));

        // And through XMI text.
        String xmi = mapper.toXmi(resource);
        XMIResource reloaded = mapper.loadXmi(mapper.newResourceSet(pkg), URI.createURI("cfg.xmi"), xmi);
        assertEquals(project, mapper.toProject(reloaded));
    }

    @SuppressWarnings("unchecked")
    @Test
    void liveEObjectKeyedPutIsRecordedWithAnIdKey() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject config = EcoreUtil.create(configClass);
        resource.getContents().add(config);
        EObject node = EcoreUtil.create(nodeClass);
        node.eSet(nodeName, "n");
        ((List<EObject>) config.eGet(members)).add(node);        // Create(node), a plain member
        ((EMap<EObject, String>) config.eGet(roles)).put(node, "admin"); // MapOperation put, key = node id

        MapOperation put = ps.pendingOperations().stream()
                .filter(o -> o instanceof MapOperation).map(o -> (MapOperation) o)
                .filter(m -> m.featureName().equals("roles")).findFirst().orElseThrow();
        assertTrue(put.key() instanceof ModelElementId, "the key is the Node's element id, not a scalar");
        assertEquals(MapValue.datatype("admin"), put.newValue());
        // A non-containment key mints no Create for the key element (it is created via `members`).
        assertEquals(1, ps.pendingOperations().stream().filter(o -> o instanceof CreateDeleteOperation
                && ((CreateDeleteOperation) o).elements().stream().anyMatch(e -> "Node".equals(e.type()))).count());

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ps.pendingOperations()) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    @SuppressWarnings("unchecked")
    @Test
    void aContainmentKeyedPutRecordsBothTheKeyCreateAndTheEntry() {
        ResourceSet rs = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) rs.createResource(URI.createURI("live3.xmi"));
        ProjectSpace ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);

        EObject config = EcoreUtil.create(configClass);
        resource.getContents().add(config);
        EObject key = EcoreUtil.create(nodeClass);
        key.eSet(nodeName, "k");
        ((EMap<EObject, String>) config.eGet(owners)).put(key, "team"); // Create(key) + MapOperation put

        List<AbstractOperation> ops = ps.pendingOperations();
        assertTrue(ops.stream().anyMatch(o -> o instanceof CreateDeleteOperation cd && !cd.isDelete()
                && cd.elements().stream().anyMatch(e -> "Node".equals(e.type()))), "the contained key is created");
        assertTrue(ops.stream().anyMatch(o -> o instanceof MapOperation m
                && m.featureName().equals("owners") && m.key() instanceof ModelElementId), "keyed by the key's id");

        Project replayed = new InMemoryProject();
        for (AbstractOperation op : ops) {
            op.apply(replayed);
        }
        assertEquals(mapper.toProject(resource), replayed);
    }

    // ---- helpers ---------------------------------------------------------------

    private static int count(Iterable<ModelElementId> ids) {
        int n = 0;
        for (ModelElementId ignored : ids) {
            n++;
        }
        return n;
    }

    private static ModelElementId config(Project p) {
        for (ModelElementId id : p.elementIds()) {
            if ("Config".equals(p.element(id).type())) {
                return id;
            }
        }
        throw new AssertionError("no Config element");
    }
}
