package com.humanfactor.emf.repository.emf;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.client.workspace.directory.Structure;
import com.humanfactor.emf.repository.clientkit.emf.EmfEnums;
import com.humanfactor.emf.repository.clientkit.emf.EmfFeatureMaps;
import com.humanfactor.emf.repository.clientkit.emf.EmfMaps;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a neutral {@link Project} against an <b>Ecore</b> metamodel, per element, without materialising the
 * project — the Ecore counterpart of {@code RubricValidator}, and the piece that makes server-side conformance
 * reachable for the one metamodel family Vellum's EMF clients actually use
 * ([ADR 0019] slice 2; {@code docs/design/scoping-an-ecore-conformance-validator.md} §4 "Shape B").
 *
 * <h2>Why this is not EMF's {@code Diagnostician}</h2>
 *
 * <p>{@code EmfValidationConstraint} already runs the real {@code Diagnostician}, and it is strictly more
 * thorough than this: it sees {@code EValidator}s, generated constraints and OCL. It gets there by mapping the
 * whole {@code Project} into an EMF {@code ResourceSet} — <b>the entire model as {@code EObject}s</b> — which is
 * the restart {@code OutOfMemoryError} (ADR 0017 phase 11) with a commit on top of it. That is the right shape
 * for a scheduled sweep and the wrong shape for a commit path, so the two coexist deliberately: the
 * {@code Diagnostician} on a schedule, this on the commit.
 *
 * <p>So this reads the metamodel <em>as data</em> and interprets it, element by element. What it therefore
 * <b>cannot</b> check is named here rather than discovered later:
 *
 * <ul>
 *   <li><b>Anything an {@code EValidator} or OCL constraint says.</b> Those are written against
 *       {@code EObject}s and there are none here.</li>
 *   <li><b>Whole-state invariants</b> — keyed uniqueness, sibling uniqueness, containment acyclicity, "exactly
 *       one container". Each is a property of the state rather than of an element. Vellum's
 *       {@code IntegrityConstraint}s cover these on a sweep.</li>
 *   <li><b>Any datatype constraint beyond the value's Java class.</b> A reflectively-loaded {@code .ecore} has
 *       no generated factory, so a custom datatype's {@code createFromString} would accept every string — a
 *       check that cannot fail is worse than an absent one, because it reads as coverage.</li>
 * </ul>
 *
 * <h2>The promotion constraint, which decides the whole implementation</h2>
 *
 * <p>A lazily-resolved {@code Project} (ADR 0017) has two readers: {@code element(id)} <b>promotes</b> — it
 * decodes and keeps the result in the overlay — while {@link Project#elementForReading} does not, and
 * {@link Project#contains} never decodes at all. A validator written in the obvious idiom therefore
 * materialises exactly what it walks, which on the commit path is the thing ADR 0017 exists to prevent. <b>This
 * class never calls {@code element(id)}</b>; existence is answered by {@code contains}, and every read is
 * {@code elementForReading}. {@code EcoreValidatorLeavesALazyProjectLazyTest} asserts that with
 * {@code residentElements()} rather than arguing it.
 *
 * <h2>It validates against the uploaded artifact, not against what the JVM happens to have registered</h2>
 *
 * <p>The classes are indexed once, from the {@link EPackage}s this validator was built with — the ones
 * {@link EcoreConformance} parsed out of the project's stored {@code .ecore}. Nothing consults
 * {@code EPackage.Registry}. That is the point of ADR 0008 Option B: a governed project is enforced against the
 * schema that travelled with it, so a server with a newer generated metamodel on its classpath cannot silently
 * judge an older project by it.
 *
 * <p>Elements are keyed by {@code EClass} <em>simple name</em> (that is all a {@code ModelElement} carries), so a
 * name two packages in the artifact both declare is <b>ambiguous</b> and reported as such. {@code EmfTypes}
 * throws on that case when rebuilding EMF, which is right there and wrong here: a validator that throws inside
 * a commit reports no violations at all and, under the {@code FLAG} posture, looks exactly like a conformant
 * model (ADR 0019 §2.6). Nothing in this class throws.
 *
 * <h2>Agreeing with the mapper about what a value looks like</h2>
 *
 * <p>The neutral model carries scalars and strings, so {@code EmfModelMapper} stores an enum as its literal
 * <em>name</em> and a custom datatype as its EMF <em>factory string</em> ({@code EmfEnums}), and it skips a
 * feature-map member in favour of the group feature that holds it ({@code EmfFeatureMaps}). A validator that
 * expected the EMF instance would report a type mismatch on every enum in the model, and one that read a group
 * member would call every feature-map child's value missing.
 *
 * <p>So the three predicates that decide this — {@code EmfEnums.isNativeScalar},
 * {@code EmfFeatureMaps.isFeatureMapFeature}/{@code isFeatureMapMember}, {@code EmfMaps.isMapFeature} — are
 * <b>called, not re-derived</b>. They were package-private to the mapper's own package and are now shared,
 * because they are the one definition of what the mapper wrote and a second copy here is the shape ADR 0018 is
 * about: a rule in two places, agreeing until one of them is edited.
 * {@code EcoreConformanceAgreesWithTheMapperTest} then pins the layer above — that the checks built on those
 * predicates accept what the real mapper really produces — by round-tripping a model through it and requiring
 * zero violations.
 *
 * <h2>Two places where it deliberately reports less than EMF would</h2>
 *
 * <p>Both arise because the neutral form is lossy in a way no validator can see past, and in both the choice is
 * to <b>under-report rather than over-report</b>: this validator's output can refuse a commit, and refusing a
 * legal write is a worse failure than missing an illegal one.
 *
 * <ul>
 *   <li><b>A required feature whose type has a default.</b> EMF reports a required single-valued feature as
 *       violated when {@code eGet(f, false)} is null, and a primitive never is — so a {@code lowerBound="1"}
 *       {@code EInt} is never reported by EMF either. {@code toModelElement} only stores a feature it finds
 *       {@code eIsSet}, so absence here means "unset", which for a defaulted type is legal. Hence: reported only
 *       when the feature has no default value.</li>
 *   <li><b>An unsettable feature.</b> {@code ModelElement.setAttribute(f, null)} <em>removes</em> the key, so
 *       "unset" and "explicitly set to null" are the same state in the neutral model. For an unsettable feature
 *       EMF distinguishes them ({@code !eIsSet} is the violation, a deliberate null is not), and nothing here
 *       can. Required unsettable features are therefore not reported.</li>
 * </ul>
 *
 * <h2>Reserved project structure</h2>
 *
 * <p>A project shared through the client kit may carry Vellum's own structure nodes — a {@code ProjectStructure}
 * root with {@code Folder}/{@code Model} children (spec §6.1) — which the <em>domain</em> metamodel does not
 * declare. Reported naively that is one {@code unknown-type} per node on every commit. {@code domainOnly} strips
 * them by walking the {@code container} chain rather than by matching type names, precisely so that a domain
 * class called {@code Model} is safe; it strips them into a fresh {@code InMemoryProject}, which is a full copy
 * and therefore not available here. So the same container-chain test is applied in place, and only when the
 * project actually holds a structure root — a project without one pays a single {@code contains} call.
 */
public final class EcoreModelValidator implements ModelValidator {

    private static final Map<Class<?>, Class<?>> BOXED = Map.of(
            boolean.class, Boolean.class, byte.class, Byte.class, short.class, Short.class,
            int.class, Integer.class, long.class, Long.class, float.class, Float.class,
            double.class, Double.class, char.class, Character.class);

    private final String metamodelId;
    private final Map<String, EClass> byName;
    private final Set<String> ambiguous;

    EcoreModelValidator(String metamodelId, List<EPackage> packages) {
        this.metamodelId = metamodelId;
        Map<String, EClass> index = new LinkedHashMap<>();
        Map<String, String> declaringNsUri = new LinkedHashMap<>();
        Set<String> clashes = new LinkedHashSet<>();
        for (EPackage pkg : packages) {
            indexPackage(pkg, index, declaringNsUri, clashes);
        }
        this.byName = Map.copyOf(index);
        this.ambiguous = Set.copyOf(clashes);
    }

    /** Indexes {@code pkg}'s classes and, recursively, its sub-packages' — by simple name, recording clashes. */
    private static void indexPackage(EPackage pkg, Map<String, EClass> index,
                                     Map<String, String> declaringNsUri, Set<String> clashes) {
        for (EClassifier classifier : pkg.getEClassifiers()) {
            if (classifier instanceof EClass eClass && eClass.getName() != null) {
                String name = eClass.getName();
                String previous = declaringNsUri.get(name);
                if (previous == null) {
                    index.put(name, eClass);
                    declaringNsUri.put(name, String.valueOf(pkg.getNsURI()));
                } else if (!previous.equals(String.valueOf(pkg.getNsURI()))) {
                    clashes.add(name); // two packages of one artifact, one simple name — see the class comment
                }
            }
        }
        for (EPackage sub : pkg.getESubpackages()) {
            indexPackage(sub, index, declaringNsUri, clashes);
        }
    }

    /** The metamodel id this validator was reconstructed for — what a diagnostic names. */
    public String metamodelId() {
        return metamodelId;
    }

    /** The {@code EClass} simple names this validator will accept, for a caller that wants to report the set. */
    public Set<String> knownTypes() {
        return byName.keySet();
    }

    @Override
    public List<Violation> validate(Project project) {
        List<Violation> out = new ArrayList<>();
        Set<ModelElementId> reserved = reservedStructure(project);
        for (ModelElementId id : project.elementIds()) {
            if (reserved.contains(id)) {
                continue;
            }
            ModelElement element = project.elementForReading(id);
            if (element != null) {
                validateElement(project, element, out);
            }
        }
        return out;
    }

    /**
     * Incremental validation (ADR 0013): the elements {@code change} could have made non-conformant, given a
     * conformant base. That closure is the same one {@code RubricValidator} derives, for the same reason — every
     * check here is local to the element it is reported on, except a reference check, which depends on its
     * target's <em>existence</em> and <em>class</em>:
     *
     * <ul>
     *   <li>every element the change <b>touched</b> (a feature edit, a create, a delete), since its own values
     *       may now break a local rule; plus</li>
     *   <li>when the change created or deleted anything, every element that <b>references</b> one of those ids,
     *       since only an existence or class change at the target can turn a valid reference into a dangling or
     *       mistyped one.</li>
     * </ul>
     *
     * <p>So a change that only edits attributes costs work proportional to the change. A <b>structural</b> change
     * costs a scan of the whole state — and that scan is the one cost this design does not remove, only make
     * non-promoting (the scoping note's §5 option 1, chosen over a client-side rule or a reverse-reference index
     * on its §6 decision rule: measure the cheap thing first). {@code EcoreValidationCostTest} prints what that
     * scan costs at scale; it reads through {@link Project#elementForReading}, so it costs time and garbage and
     * no residency.
     */
    @Override
    public List<Violation> validate(Project resulting, ChangePackage change) {
        Set<ModelElementId> touched = new LinkedHashSet<>();
        Set<ModelElementId> structural = new LinkedHashSet<>();
        collectAffected(change.operations(), touched, structural);

        Set<ModelElementId> affected = new LinkedHashSet<>();
        for (ModelElementId id : touched) {
            if (resulting.contains(id)) {
                affected.add(id); // a deleted element is gone; its referrers carry the check instead
            }
        }
        if (!structural.isEmpty()) {
            for (ModelElementId id : resulting.elementIds()) {
                ModelElement e = resulting.elementForReading(id);
                if (e != null && referencesAny(e, structural)) {
                    affected.add(id);
                }
            }
        }

        List<Violation> out = new ArrayList<>();
        for (ModelElementId id : affected) {
            if (isReserved(resulting, id)) {
                continue;
            }
            ModelElement element = resulting.elementForReading(id);
            if (element != null) {
                validateElement(resulting, element, out);
            }
        }
        return out;
    }

    private static void collectAffected(List<AbstractOperation> operations, Set<ModelElementId> touched,
                                        Set<ModelElementId> structural) {
        for (AbstractOperation op : operations) {
            if (op instanceof CompositeOperation composite) {
                collectAffected(composite.subOperations(), touched, structural);
            } else if (op instanceof FeatureOperation feature) {
                touched.add(feature.modelElementId());
            } else if (op instanceof CreateDeleteOperation cd) {
                for (ModelElement e : cd.elements()) {
                    touched.add(e.id());
                    structural.add(e.id());
                }
            }
        }
    }

    private static boolean referencesAny(ModelElement element, Set<ModelElementId> targets) {
        for (List<ModelElementId> refs : element.allReferences().values()) {
            for (ModelElementId ref : refs) {
                if (targets.contains(ref)) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- reserved structure ---------------------------------------------------------------------------------

    /**
     * The reserved-structure ids, or an empty set when this project carries none — which is one
     * {@link Project#contains} call in the common case. When it does carry them, this is the container-chain walk
     * {@code EmfModelMapper.domainOnly} uses, read non-promotingly and without building a copy.
     */
    private static Set<ModelElementId> reservedStructure(Project project) {
        if (!project.contains(Structure.STRUCTURE_ROOT)) {
            return Set.of();
        }
        Set<ModelElementId> reserved = new HashSet<>();
        reserved.add(Structure.STRUCTURE_ROOT);
        for (ModelElementId id : project.elementIds()) {
            if (reachesStructureRoot(project, id)) {
                reserved.add(id);
            }
        }
        return reserved;
    }

    /** Whether one id is reserved structure — the per-element form, for the incremental path's small closure. */
    private static boolean isReserved(Project project, ModelElementId id) {
        return project.contains(Structure.STRUCTURE_ROOT) && reachesStructureRoot(project, id);
    }

    private static boolean reachesStructureRoot(Project project, ModelElementId id) {
        Set<ModelElementId> chain = new HashSet<>();
        for (ModelElementId cur = id; cur != null && chain.add(cur); ) {
            if (cur.equals(Structure.STRUCTURE_ROOT)) {
                return true;
            }
            ModelElement element = project.elementForReading(cur);
            if (element == null) {
                return false;
            }
            List<ModelElementId> container = referencesOf(element, Structure.CONTAINER);
            cur = container.isEmpty() ? null : container.get(0);
        }
        return false;
    }

    // ---- per-element checks --------------------------------------------------------------------------------

    private void validateElement(Project project, ModelElement element, List<Violation> out) {
        String elementId = element.id().value();
        String type = element.type();
        if (ambiguous.contains(type)) {
            out.add(Violation.element("ambiguous-type", elementId,
                    "the type name '" + type + "' is declared by more than one package of metamodel '"
                            + metamodelId + "', and a Vellum element carries only the simple name, so which "
                            + "class was meant cannot be recovered"));
            return;
        }
        EClass eClass = byName.get(type);
        if (eClass == null) {
            out.add(Violation.element("unknown-type", elementId,
                    "no EClass '" + type + "' in metamodel '" + metamodelId + "'"));
            return;
        }
        if (eClass.isAbstract()) {
            out.add(Violation.element("abstract-type", elementId,
                    "'" + type + "' is abstract and cannot be instantiated"));
        }
        for (String feature : featuresPresentOn(element)) {
            if (eClass.getEStructuralFeature(feature) == null) {
                out.add(Violation.feature("undeclared-feature", elementId, feature,
                        "'" + type + "' declares no feature '" + feature + "'"));
            }
        }
        for (EStructuralFeature feature : eClass.getEAllStructuralFeatures()) {
            if (feature.isTransient() || EmfFeatureMaps.isFeatureMapMember(feature)) {
                continue; // not persisted by the mapper: a computed view, or a group member the group carries
            }
            if (feature instanceof EAttribute attribute) {
                checkAttribute(element, elementId, attribute, out);
            } else if (feature instanceof EReference reference) {
                checkReference(project, element, elementId, reference, out);
            }
        }
    }

    /**
     * Every feature name this element actually carries a value under, in all four structures that can hold one.
     *
     * <p>A name mapped to an <b>empty</b> collection carries nothing and is skipped. That is not defensive
     * tidying: {@code ModelElement}'s per-feature accessors are get-or-create
     * ({@code references(f).computeIfAbsent(...)}), so any reader that asks about a feature leaves an empty
     * entry behind under that name — including, before this was fixed, this validator's own container-chain
     * walk, which made every domain element report an undeclared {@code container} feature.
     */
    private static Set<String> featuresPresentOn(ModelElement element) {
        Set<String> present = new LinkedHashSet<>(element.attributes().keySet());
        addNonEmpty(element.allMultiAttributes(), present);
        addNonEmpty(element.allReferences(), present);
        addNonEmpty(element.allMaps(), present);
        addNonEmpty(element.allFeatureMaps(), present);
        return present;
    }

    /** Adds the names whose value is a non-empty collection or map; both shapes occur among the four views. */
    private static void addNonEmpty(Map<String, ?> values, Set<String> into) {
        values.forEach((feature, held) -> {
            boolean empty = held instanceof Collection<?> c ? c.isEmpty()
                    : held instanceof Map<?, ?> m && m.isEmpty();
            if (!empty) {
                into.add(feature);
            }
        });
    }


    /**
     * This element's targets under {@code feature}, read without creating anything — see
     * {@link #featuresPresentOn}. {@code element.references(f)} would both mutate an {@code InMemoryProject}'s
     * own element (the contract on {@link Project#elementForReading} forbids exactly that) and allocate one
     * list per declared feature per element on the commit path.
     */
    private static List<ModelElementId> referencesOf(ModelElement element, String feature) {
        return element.allReferences().getOrDefault(feature, List.of());
    }

    private void checkAttribute(ModelElement element, String elementId, EAttribute attribute,
                                List<Violation> out) {
        String name = attribute.getName();
        if (EmfFeatureMaps.isFeatureMapFeature(attribute)) {
            // The group's storage: entries, not datatype values. Multiplicity is still checkable from the count.
            checkMultiplicity(elementId, attribute,
                    element.allFeatureMaps().getOrDefault(name, List.of()).size(), out);
            return;
        }
        List<Object> values = attribute.isMany()
                ? element.allMultiAttributes().getOrDefault(name, List.of())
                : singleValue(element.getAttribute(name));
        if (values.isEmpty() && !attribute.isMany() && attribute.getLowerBound() >= 1) {
            // Only when EMF would report it too, and only when the neutral form can tell: see the class comment.
            if (attribute.getDefaultValue() == null && !attribute.isUnsettable()) {
                out.add(Violation.feature("multiplicity", elementId, name,
                        "required attribute is not set, and '" + typeName(attribute) + "' has no default value"));
            }
            return;
        }
        checkMultiplicity(elementId, attribute, values.size(), out);
        for (Object value : values) {
            checkValue(elementId, attribute, value, out);
        }
    }

    private void checkValue(String elementId, EAttribute attribute, Object value, List<Violation> out) {
        if (value == null) {
            return; // unrepresentable as "set to null" in the neutral model — see the class comment
        }
        String name = attribute.getName();
        if (!(attribute.getEType() instanceof EDataType dataType)) {
            return; // an EAttribute whose type is not a datatype is a malformed metamodel, not a model fault
        }
        if (dataType instanceof EEnum eEnum) {
            if (!(value instanceof String literal)) {
                out.add(Violation.feature("type-mismatch", elementId, name,
                        "an enum value travels as its literal name, so a " + value.getClass().getSimpleName()
                                + " cannot be a '" + eEnum.getName() + "'"));
            } else if (eEnum.getEEnumLiteral(literal) == null) {
                out.add(Violation.feature("enum-membership", elementId, name,
                        "'" + literal + "' is not a literal of '" + eEnum.getName() + "' " + literals(eEnum)));
            }
            return;
        }
        Class<?> instanceClass = dataType.getInstanceClass();
        if (instanceClass == null) {
            return; // a dynamic datatype with no Java class: nothing to compare the value against
        }
        if (EmfEnums.isNativeScalar(dataType)) {
            Class<?> expected = BOXED.getOrDefault(instanceClass, instanceClass);
            if (!expected.isInstance(value)) {
                out.add(Violation.feature("type-mismatch", elementId, name,
                        "expected " + expected.getSimpleName() + " for '" + typeName(attribute) + "', got "
                                + value.getClass().getSimpleName()));
            }
            return;
        }
        // A custom datatype travels as its EMF factory string; that it is a String is all this can check.
        if (!(value instanceof String)) {
            out.add(Violation.feature("type-mismatch", elementId, name,
                    "a '" + typeName(attribute) + "' value travels as its factory string, got "
                            + value.getClass().getSimpleName()));
        }
    }

    private void checkReference(Project project, ModelElement element, String elementId, EReference reference,
                                List<Violation> out) {
        String name = reference.getName();
        if (EmfMaps.isMapFeature(reference)) {
            // Map cells live on the owner, not as reference targets. Multiplicity is still checkable.
            checkMultiplicity(elementId, reference,
                    element.allMaps().getOrDefault(name, Map.of()).size(), out);
            return;
        }
        List<ModelElementId> targets = referencesOf(element, name);
        checkMultiplicity(elementId, reference, targets.size(), out);
        EClass expected = reference.getEReferenceType();
        for (ModelElementId target : targets) {
            if (!project.contains(target)) {
                out.add(Violation.feature("dangling-reference", elementId, name,
                        "references '" + target.value() + "', which is not in the project"));
                continue;
            }
            if (expected == null || expected.eIsProxy() || byName.get(expected.getName()) == null) {
                // The artifact does not carry the target's class (a single .ecore whose cross-metamodel href
                // did not travel), so there is nothing to compare against. Reported once per element rather
                // than guessed: a type check against a proxy would pass for everything.
                continue;
            }
            ModelElement targetElement = project.elementForReading(target);
            if (targetElement == null) {
                continue; // contains() said yes; a race or a tombstone, not a conformance fault
            }
            EClass actual = byName.get(targetElement.type());
            if (actual == null) {
                continue; // the target's own unknown-type violation is reported on the target
            }
            if (!expected.isSuperTypeOf(actual)) {
                out.add(Violation.feature("type-mismatch", elementId, name,
                        "references '" + target.value() + "' of type '" + actual.getName() + "', but '" + name
                                + "' accepts '" + expected.getName() + "'"));
            }
        }
    }

    private static void checkMultiplicity(String elementId, EStructuralFeature feature, int count,
                                          List<Violation> out) {
        int lower = feature.getLowerBound();
        int upper = feature.getUpperBound();
        if (count < lower) {
            out.add(Violation.feature("multiplicity", elementId, feature.getName(),
                    count + " value(s) for a feature whose lower bound is " + lower));
        }
        if (upper >= 0 && count > upper) {
            out.add(Violation.feature("multiplicity", elementId, feature.getName(),
                    count + " value(s) for a feature whose upper bound is " + upper));
        }
    }

    private static List<Object> singleValue(Object value) {
        return value == null ? List.of() : List.of(value);
    }

    private static String typeName(EAttribute attribute) {
        return attribute.getEType() == null ? "?" : attribute.getEType().getName();
    }

    private static String literals(EEnum eEnum) {
        Collection<String> names = new ArrayList<>();
        eEnum.getELiterals().forEach(l -> names.add(l.getName()));
        return names.toString();
    }
}
