package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.FeatureOperation;
import com.humanfactor.emf.repository.validate.ModelValidator;
import com.humanfactor.emf.repository.validate.Violation;
import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdModelMapping;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Attribute;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Clazz;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Datatype;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.EnumType;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Feature;
import com.humanfactor.emf.repository.clientkit.jsonld.rubric.Rubric.Reference;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Checks a neutral {@link Project} for instance-conformance against a {@link Rubric} (ADR 0013) — the read-only
 * validator step-1 of the enforcement roadmap. It reports {@link Violation}s; it never mutates and never decides a
 * posture (repair/reject/warn is the calling seam's job). This is the Rubric analogue of EMF's {@code Diagnostician}.
 *
 * <p>For each element whose type resolves to a <b>local</b> Rubric class it checks, per declared feature:
 * <ul>
 *   <li><b>type</b> — the element's class is declared and not {@code abstract};</li>
 *   <li><b>multiplicity</b> — the value count honours {@code required}/{@code lower}/{@code upper} (a single-valued
 *       feature admits at most one);</li>
 *   <li><b>reference integrity</b> — every target is present (no dangling id) and, when the declared target class is
 *       local, the target element's type is a kind of it;</li>
 *   <li><b>reference uniqueness</b> — no target appears twice (references are unique, finding&nbsp;#4);</li>
 *   <li><b>attribute uniqueness</b> — a many-valued attribute declared {@code unique} holds no duplicate value
 *       (mirroring {@code EAttribute.isUnique}); a non-unique attribute is a bag and is not checked;</li>
 *   <li><b>enum membership</b> — an enum-typed attribute's values are declared literals;</li>
 *   <li><b>datatype pattern</b> — a custom-datatype attribute's values match the datatype's {@code pattern}.</li>
 * </ul>
 *
 * <p><b>Strictness</b> governs only the unknown case: under {@link Strictness#STRICT} an element whose type is not a
 * resolvable class is a {@code unknown-type} violation; under {@link Strictness#LENIENT} (the default) it is skipped,
 * so a project mixing schema-covered and reserved/foreign elements validates the covered part and passes the rest —
 * the same graceful degradation {@link RubricLift} gives at ingress.
 *
 * <p><b>Scope (step 1).</b> Deep, feature-level checks run for classes local to this Rubric. An <em>imported</em>
 * class ({@code alias:Type}) is checked only for existence via the {@link RubricResolver}; its feature-level and
 * cross-metamodel subtype checks are a follow-on. Feature maps, {@code idFeature} identity, {@code opposite}
 * consistency, and built-in datatype value typing are not yet checked (ADR 0013 consequences).
 */
public final class RubricValidator implements ModelValidator {

    /** How the validator treats an element whose type does not resolve to a declared class. */
    public enum Strictness {
        /** An unresolved type is a {@code unknown-type} violation. */
        STRICT,
        /** An unresolved type is skipped (validate the schema-covered part, pass the rest). */
        LENIENT
    }

    private final Rubric rubric;
    private final RubricResolver resolver;
    private final Strictness strictness;

    private RubricValidator(Rubric rubric, RubricResolver resolver, Strictness strictness) {
        this.rubric = rubric;
        this.resolver = resolver;
        this.strictness = strictness;
    }

    /** A lenient validator over {@code rubric} with no imported-metamodel resolver — the common self-contained case. */
    public static RubricValidator of(Rubric rubric) {
        return new RubricValidator(rubric, RubricResolver.none(), Strictness.LENIENT);
    }

    /** A validator over {@code rubric} with an explicit import {@code resolver} and {@code strictness}. */
    public static RubricValidator of(Rubric rubric, RubricResolver resolver, Strictness strictness) {
        return new RubricValidator(rubric, resolver, strictness);
    }

    @Override
    public List<Violation> validate(Project project) {
        List<Violation> out = new ArrayList<>();
        for (ModelElementId id : project.elementIds()) {
            // elementForReading, not element: this is a walk over every element of the project, and `element`
            // keeps what it decodes in a lazy project's overlay (ADR 0017 §4.4). Nothing below retains or
            // mutates what it is handed, which is what that contract asks of a caller.
            ModelElement element = project.elementForReading(id);
            if (element != null) {
                validateElement(project, element, out);
            }
        }
        return out;
    }

    /**
     * Incremental validation (ADR 0013): re-checks only the elements {@code change} could have affected, given a
     * conformant base. That closure is
     * <ul>
     *   <li>every element the change <b>touched</b> — a feature edit, a create, or a delete — since its own values may
     *       now violate a local rule (type, multiplicity, enum, pattern, uniqueness, or a reference it holds); plus</li>
     *   <li>every element that <b>references</b> an element the change created or deleted, since only an existence/type
     *       change of a target can turn a previously-valid reference into a dangling or type-mismatched one. A change
     *       that merely edits an element's attributes cannot invalidate its referrers, so no referrer scan is needed
     *       unless the change actually adds or removes an element.</li>
     * </ul>
     * All the validator's other checks are local to the element they are reported on, so an element outside this closure
     * cannot gain a violation the change is responsible for. The result therefore equals a full {@link #validate(Project)}
     * of {@code resulting} whenever the base was conformant — the contract the server relies on. When the change adds or
     * removes nothing, the referrer scan is skipped and the cost is proportional to the change, not the model.
     */
    @Override
    public List<Violation> validate(Project resulting, ChangePackage change) {
        Set<ModelElementId> touched = new LinkedHashSet<>();
        Set<ModelElementId> structural = new LinkedHashSet<>(); // created or deleted — the only referrer-affecting kinds
        collectAffected(change.operations(), touched, structural);

        Set<ModelElementId> affected = new LinkedHashSet<>();
        for (ModelElementId id : touched) {
            if (resulting.contains(id)) {
                affected.add(id); // a deleted element is gone from `resulting`; its referrers carry the check instead
            }
        }
        if (!structural.isEmpty()) {
            for (ModelElementId id : resulting.elementIds()) {
                // The referrer scan is the one O(model) walk this design keeps, so it is also the one that most
                // needs to read without promoting: see validate(Project) above.
                ModelElement e = resulting.elementForReading(id);
                if (e != null && referencesAny(e, structural)) {
                    affected.add(id);
                }
            }
        }

        List<Violation> out = new ArrayList<>();
        for (ModelElementId id : affected) {
            ModelElement element = resulting.elementForReading(id);
            if (element != null) {
                validateElement(resulting, element, out);
            }
        }
        return out;
    }

    /** Gathers the ids a change touched (feature-edited, created, or deleted) and the subset that created or deleted. */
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
                    structural.add(e.id()); // a create or delete changes an id's existence/type — its referrers matter
                }
            }
        }
    }

    /** Whether {@code element} holds a reference to any id in {@code targets} (across all its reference features). */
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

    private void validateElement(Project project, ModelElement element, List<Violation> out) {
        String elementId = element.id().value();
        checkRecordedOwner(project, element, elementId, out);
        Resolved resolved = resolveClass(element.type());
        if (resolved == null || resolved.rubric() != rubric) {
            // Unresolved, or an imported class we only existence-check: nothing local to validate against.
            if (resolved == null && strictness == Strictness.STRICT) {
                out.add(Violation.element("unknown-type", elementId,
                        "type '" + element.type() + "' does not resolve to a declared class"));
            }
            return;
        }
        Clazz clazz = rubric.clazz(resolved.className()).orElseThrow();
        if (clazz.isAbstract()) {
            out.add(Violation.element("abstract-type", elementId,
                    "type '" + resolved.className() + "' is abstract and cannot be instantiated"));
        }
        for (Feature feature : rubric.effectiveFeatures(resolved.className())) {
            if (feature instanceof Attribute attribute) {
                checkAttribute(element, elementId, attribute, out);
            } else if (feature instanceof Reference reference) {
                checkReference(project, element, elementId, reference, out);
            }
            // A feature map is not value-checked in step 1.
        }
    }

    /**
     * A node's recorded owner must actually hold it.
     *
     * <h2>The claim nobody was checking</h2>
     * Rubric records containment as a back-pointer on the child — {@code @vellum:owner} and
     * {@code @vellum:ownerFeature} — because a generic JSON-LD document has no schema to answer "is this predicate
     * containment?" by name. The back-pointer is therefore <b>data</b>, and like any data it can be wrong: an
     * element can name an owner that does not list it.
     *
     * <p>Nothing reported that, and nothing could. An element no one contains is a <em>root</em>, and roots are
     * legal, so a beheaded child is indistinguishable from a legitimate top-level node by any single-state
     * invariant — {@code SingleContainerConstraint} and {@code ReferentialIntegrityConstraint} both read such a
     * project as clean. The back-pointer is the one piece of evidence that the element was <em>meant</em> to be
     * contained, which is exactly why checking it can tell the two apart.
     *
     * <h2>What produces one</h2>
     * Ingress does, today, and that is what this was written for. {@code RubricNormalizer} clamps a multi-valued
     * feature to its declared {@code upper} at ingest — "repair, don't reject" — by dropping the tail of the
     * owner's list. The dropped children stay in the project with their back-pointers intact, so a document whose
     * containment feature overruns its bound lifts to a model with orphans that claim an owner, and
     * {@code toModel} then drops them on the way out: a round trip that loses data silently. Measured, not
     * supposed. It is reported here rather than repaired there, because clamping is a deliberate ingest policy and
     * a validator is where this repository says a non-repairable finding belongs.
     *
     * <h2>Both structures an owner can hold a child in</h2>
     * A plain reference list and a feature-map entry. Rubric's grammar puts containment in both — mixed content is
     * a feature map whose members can be containment refs — so a check reading only {@code references()} would
     * call every feature-map child an orphan. Keyed maps are the third structure a {@code ModelElement} can hold
     * an id in and are deliberately not walked: Rubric has no map-valued feature, so a branch for them could not
     * run, and an unreachable reader of an edge kind is the shape this codebase has twice found decaying unnoticed.
     */
    private void checkRecordedOwner(Project project, ModelElement element, String elementId, List<Violation> out) {
        JsonLdModelMapping.RecordedOwner recorded = JsonLdModelMapping.recordedOwnerOf(element).orElse(null);
        if (recorded == null) {
            return; // records no owner: a root, which is legal
        }
        ModelElement owner = project.elementForReading(recorded.owner());
        if (owner == null) {
            out.add(Violation.element("orphaned-child", elementId,
                    "records owner '" + recorded.owner().value() + "' via '" + recorded.feature()
                            + "', but that element is not in the project"));
            return;
        }
        if (!holds(owner, recorded.feature(), element.id())) {
            out.add(Violation.element("orphaned-child", elementId,
                    "records owner '" + recorded.owner().value() + "' via '" + recorded.feature()
                            + "', but that feature does not hold it — the element is contained by nothing, which "
                            + "no state invariant reports because an uncontained element is a legal root"));
        }
    }

    /**
     * Whether {@code owner} holds {@code childId} under {@code feature}, in either structure that can.
     *
     * <p>Read through the {@code all*()} views rather than {@code references(f)} / {@code featureMap(f)}, which
     * are <b>get-or-create</b> ({@code computeIfAbsent}) and so leave an empty entry behind under every feature
     * name they are asked about. That is a write, and {@link Project#elementForReading}'s contract is that the
     * caller does neither retain nor mutate what it is handed — which on an {@code InMemoryProject} is the
     * project's own element, because {@code elementForReading} is a default delegating to {@code element}.
     */
    private static boolean holds(ModelElement owner, String feature, ModelElementId childId) {
        if (referencesOf(owner, feature).contains(childId)) {
            return true;
        }
        for (FeatureMapEntry entry : owner.allFeatureMaps().getOrDefault(feature, List.of())) {
            if (entry.isReference() && childId.equals(entry.value().reference())) {
                return true;
            }
        }
        return false;
    }

    private void checkAttribute(ModelElement element, String elementId, Attribute a, List<Violation> out) {
        List<Object> values = attributeValues(element, a);
        checkMultiplicity(elementId, a.name(), a.many(), a.required(), a.lower(), a.upper(), values.size(), out);

        if (a.many() && a.unique() && new HashSet<>(values).size() != values.size()) {
            out.add(Violation.feature("duplicate-attribute", elementId, a.name(),
                    "attribute holds a duplicate value: " + values + " (declared unique)"));
        }

        EnumType enumType = rubric.enums().get(a.type());
        Datatype datatype = rubric.datatypes().get(a.type());
        if (enumType != null) {
            for (Object v : values) {
                if (v != null && !enumType.accepts(v)) {
                    out.add(Violation.feature("enum-membership", elementId, a.name(),
                            "value '" + v + "' is not a literal of enum '" + a.type() + "' " + enumType.literals()
                                    + (enumType.lexical().isEmpty() ? ""
                                            : " (wire spellings " + enumType.lexical() + ")")));
                }
            }
        } else if (datatype != null && datatype.pattern() != null) {
            Pattern pattern = compile(datatype.pattern());
            if (pattern != null) {
                for (Object v : values) {
                    if (v != null && !pattern.matcher(String.valueOf(v)).matches()) {
                        out.add(Violation.feature("pattern", elementId, a.name(),
                                "value '" + v + "' does not match pattern /" + datatype.pattern()
                                        + "/ of datatype '" + a.type() + "'"));
                    }
                }
            }
        }
    }

    private void checkReference(Project project, ModelElement element, String elementId, Reference r,
                                List<Violation> out) {
        List<ModelElementId> targets = referencesOf(element, r.name());
        checkMultiplicity(elementId, r.name(), r.many(), r.required(), r.lower(), r.upper(), targets.size(), out);

        if (new HashSet<>(targets).size() != targets.size()) {
            out.add(Violation.feature("duplicate-reference", elementId, r.name(),
                    "reference holds a duplicate target: " + ids(targets) + " (references are unique)"));
        }

        Resolved declaredTarget = resolveClass(r.type()); // the class the reference is declared to point at
        for (ModelElementId target : targets) {
            if (!project.contains(target)) {
                out.add(Violation.feature("dangling-reference", elementId, r.name(),
                        "references absent element '" + target.value() + "'"));
                continue;
            }
            // Type conformance only when both the declared and the actual target class are local to this Rubric.
            if (declaredTarget != null && declaredTarget.rubric() == rubric) {
                // Reading the target's class promoted the target, so validating one element pulled in its
                // referenced neighbours: a Release its tracks, each track its contents. contains() above is
                // free; this is the read that was not.
                ModelElement targetElement = project.elementForReading(target);
                Resolved actual = targetElement == null ? null : resolveClass(targetElement.type());
                if (actual != null && actual.rubric() == rubric
                        && !rubric.isKindOf(actual.className(), declaredTarget.className())) {
                    out.add(Violation.feature("type-mismatch", elementId, r.name(),
                            "target '" + target.value() + "' is a '" + actual.className() + "', not a '"
                                    + declaredTarget.className() + "'"));
                }
            }
        }
    }

    private void checkMultiplicity(String elementId, String feature, boolean many, boolean required,
                                   int lower, int upper, int count, List<Violation> out) {
        int lo = Math.max(lower, required ? 1 : 0);
        int hi = many ? upper : 1; // a single-valued feature admits at most one; upper == -1 means unbounded
        if (count < lo) {
            out.add(Violation.feature("multiplicity", elementId, feature,
                    "has " + count + " value(s), needs at least " + lo));
        }
        if (hi >= 0 && count > hi) {
            out.add(Violation.feature("multiplicity", elementId, feature,
                    "has " + count + " value(s), allows at most " + hi));
        }
    }

    // --- resolution -------------------------------------------------------------------------------------------------

    /** A class resolved to the Rubric that owns it and its local name; {@code null} when no such class resolves. */
    private record Resolved(Rubric rubric, String className) {}

    /**
     * Resolves a type string — a local {@code Type} or a qualified {@code alias:Type} — to the Rubric that declares it
     * and the local class name, or {@code null} when it does not resolve (unknown local class, unknown alias, an
     * import this resolver cannot supply, or a class absent from the imported Rubric).
     */
    private Resolved resolveClass(String type) {
        if (type == null) {
            return null;
        }
        int colon = type.indexOf(':');
        if (colon < 0) {
            return rubric.clazz(type).isPresent() ? new Resolved(rubric, type) : null;
        }
        String importedId = rubric.imports().get(type.substring(0, colon));
        if (importedId == null) {
            return null;
        }
        String local = type.substring(colon + 1);
        Optional<Rubric> imported = resolver.resolve(importedId);
        return imported.filter(r -> r.clazz(local).isPresent())
                .map(r -> new Resolved(r, local))
                .orElse(null);
    }

    private static List<Object> attributeValues(ModelElement element, Attribute a) {
        if (a.many()) {
            return element.allMultiAttributes().getOrDefault(a.name(), List.of());
        }
        Object single = element.getAttribute(a.name());
        return single == null ? List.of() : List.of(single);
    }

    /** This element's targets under {@code feature}, read without creating anything — see {@link #holds}. */
    private static List<ModelElementId> referencesOf(ModelElement element, String feature) {
        return element.allReferences().getOrDefault(feature, List.of());
    }

    private static List<String> ids(List<ModelElementId> ids) {
        List<String> out = new ArrayList<>(ids.size());
        for (ModelElementId id : ids) {
            out.add(id.value());
        }
        return out;
    }

    private static Pattern compile(String regex) {
        try {
            return Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            return null; // a malformed datatype pattern is a grammar defect, not an instance violation — skip it here
        }
    }
}
