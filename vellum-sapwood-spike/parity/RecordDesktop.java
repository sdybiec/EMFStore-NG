import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.EmfProject;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.transport.Json;
import com.humanfactor.emf.repository.transport.WireCodec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.EMap;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

/**
 * ADR 0022 phase 2, the desktop half of the recorder parity gate: runs each script in {@code parity/scripts.json} on a
 * dynamic EMF model of {@code model/plain.ecore} with the desktop's own {@code NotificationChangeRecorder} listening,
 * and writes the operations it records, in {@code WireCodec} JSON, to {@code parity/desktop/<script>.json}. The spike's
 * {@code test/parity.test.ts} runs the same scripts on Sapwood and compares. Run from the spike's directory, with the
 * repository's classpath, as {@code model/ProjectSchema.java} is:
 *
 *   java -cp "$CP" parity/RecordDesktop.java model/plain.ecore parity/scripts.json parity/desktop
 *
 * Each step is the edit an EMF app makes: {@code eSet}, list {@code add}/{@code remove}/{@code move}, {@code EMap.put}
 * and {@code removeKey}, a feature-map member's list. Objects a script creates get their name as their XMI ID before
 * they join the model, so both sides name them alike; that changes no notification and so nothing the recorder does.
 */
public class RecordDesktop {

    public static void main(String[] args) throws Exception {
        ResourceSetImpl metamodels = new ResourceSetImpl();
        metamodels.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        Resource ecore = metamodels.getResource(URI.createFileURI(Path.of(args[0]).toAbsolutePath().toString()), true);
        EPackage pkg = (EPackage) ecore.getContents().get(0);
        Map<String, Object> scripts = asMap(Json.parse(Files.readString(Path.of(args[1]))));
        Path out = Path.of(args[2]);
        Files.createDirectories(out);
        for (Object each : asList(scripts.get("scripts"))) {
            Map<String, Object> script = asMap(each);
            String name = (String) script.get("name");
            List<Object> ops = record(pkg, asList(script.get("steps")));
            Files.writeString(out.resolve(name + ".json"),
                    Json.write(Json.obj("script", name, "ops", ops)) + "\n", StandardCharsets.UTF_8);
            System.out.println(name + ": " + ops.size() + " operation(s)");
        }
    }

    private static List<Object> record(EPackage pkg, List<Object> steps) {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet set = mapper.newResourceSet(pkg);
        XMIResource resource = (XMIResource) set.createResource(URI.createURI("live.xmi"));
        Map<String, EObject> named = new HashMap<>();
        EObject lib = EcoreUtil.create(cls(pkg, "Library"));
        resource.getContents().add(lib);
        resource.setID(lib, "lib");
        named.put("lib", lib);
        for (String id : List.of("i0", "i1", "i2")) {
            EObject item = EcoreUtil.create(cls(pkg, "Item"));
            list(lib, "items").add(item);
            resource.setID(item, id);
            named.put(id, item);
        }
        // As the workbench has it: the project space is the live EMF model itself, not a copy of it.
        ProjectSpace space = new ProjectSpace("p", new EmfProject(resource, pkg));
        new NotificationChangeRecorder(resource).install(() -> space); // after the seed: the seed is shared
        for (Object raw : steps) {
            apply(pkg, resource, named, asMap(raw));
        }
        return WireCodec.encodeOps(space.pendingOperations());
    }

    @SuppressWarnings("unchecked")
    private static void apply(EPackage pkg, XMIResource resource, Map<String, EObject> named, Map<String, Object> step) {
        String op = (String) step.get("op");
        if (op.equals("create")) {
            EObject made = EcoreUtil.create(cls(pkg, (String) step.get("class")));
            String as = (String) step.get("as");
            resource.setID(made, as);
            named.put(as, made);
            Map<String, Object> attributes = step.get("attributes") == null ? Map.of() : asMap(step.get("attributes"));
            for (Map.Entry<String, Object> a : attributes.entrySet()) {
                EStructuralFeature f = feature(made, a.getKey());
                made.eSet(f, value(f, a.getValue(), named));
            }
            return;
        }
        EObject target = named.get((String) step.get("target"));
        switch (op) {
            case "set" -> {
                EStructuralFeature f = feature(target, (String) step.get("feature"));
                target.eSet(f, value(f, step.get("value"), named));
            }
            case "unset" -> target.eUnset(feature(target, (String) step.get("feature")));
            case "add" -> {
                EStructuralFeature f = feature(target, (String) step.get("feature"));
                EList<Object> list = (EList<Object>) target.eGet(f);
                Object v = value(f, step.get("value"), named);
                if (step.get("index") != null) {
                    list.add(((Number) step.get("index")).intValue(), v);
                } else {
                    list.add(v);
                }
            }
            case "remove" -> {
                EStructuralFeature f = feature(target, (String) step.get("feature"));
                ((EList<Object>) target.eGet(f)).remove(value(f, step.get("value"), named));
            }
            case "move" -> ((EList<Object>) target.eGet(feature(target, (String) step.get("feature"))))
                    .move(((Number) step.get("to")).intValue(), ((Number) step.get("from")).intValue());
            case "putEntry" -> ((EMap<String, String>) target.eGet(feature(target, (String) step.get("feature"))))
                    .put((String) step.get("key"), (String) step.get("value"));
            case "removeEntry" -> ((EMap<String, String>) target.eGet(feature(target, (String) step.get("feature"))))
                    .removeKey(step.get("key"));
            case "memberAdd", "memberRemove" -> {
                EStructuralFeature member = feature(target, (String) step.get("member"));
                EList<Object> list = (EList<Object>) target.eGet(member);
                Object v = value(member, step.get("value"), named);
                if (op.equals("memberAdd")) {
                    list.add(v);
                } else {
                    list.remove(v);
                }
            }
            default -> throw new IllegalArgumentException("unknown step " + op);
        }
    }

    private static Object value(EStructuralFeature f, Object raw, Map<String, EObject> named) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof Map<?, ?> m && m.containsKey("ref")) {
            return named.get((String) m.get("ref"));
        }
        if (raw instanceof Map<?, ?> m && m.containsKey("enum")) {
            return ((EEnum) f.getEType()).getEEnumLiteral((String) m.get("enum"));
        }
        if (raw instanceof Number n && f.getEType().getInstanceClass() == int.class) {
            return n.intValue();
        }
        return raw;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object json) {
        return (Map<String, Object>) json;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> asList(Object json) {
        return (List<Object>) json;
    }

    private static EClass cls(EPackage pkg, String name) {
        return (EClass) pkg.getEClassifier(name);
    }

    private static EStructuralFeature feature(EObject owner, String name) {
        EStructuralFeature f = owner.eClass().getEStructuralFeature(name);
        if (f == null) {
            throw new IllegalArgumentException(owner.eClass().getName() + " has no feature " + name);
        }
        return f;
    }

    @SuppressWarnings("unchecked")
    private static EList<Object> list(EObject owner, String name) {
        return (EList<Object>) owner.eGet(feature(owner, name));
    }
}
