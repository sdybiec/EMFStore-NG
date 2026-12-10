package com.humanfactor.emf.repository.it.integrity;

import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.integrity.ContainmentAcyclicConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityConstraint;
import com.humanfactor.emf.repository.integrity.IntegrityViolation;
import com.humanfactor.emf.repository.integrity.ReferentialIntegrityConstraint;
import com.humanfactor.emf.repository.integrity.SingleContainerConstraint;
import com.humanfactor.emf.repository.model.ContainmentPolicy;
import com.humanfactor.emf.repository.model.FeatureMapEntry;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.server.RepositoryService;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EClassifier;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.util.ExtendedMetaData;

/**
 * <b>Is this model well formed under its metamodel</b> — one answer for every randomized harness, asked of every
 * committed version and not only the last.
 *
 * <h2>Why it exists</h2>
 * Most of the merge defects found on 2026-12-09 left head structurally broken while every replica agreed on it:
 * half an {@code eOpposite} pair, a list order the live model invented, a dangling reference. Replica-equality cannot
 * see a broken state everyone shares, and each harness that did check structure checked its own subset, at the end of
 * the run. {@code ThePairClosureRejectsWholeEditsTest} found a defect on its first run only because it checked pairs.
 *
 * <h2>The rules are declared per model, because the system does not promise all of them everywhere</h2>
 * The torture generator writes one end of its bidirectional pair by design ("{@code apply} does not maintain inverses
 * in this model"), so whole pairs are not its invariant. Containment cycles were accepted at head on 2026-09-17. Each
 * harness says which rules its model holds, and {@link #of(EPackage...)} derives them from Ecore where there is one.
 *
 * <h2>Failing by default, since every harness it is wired into came clean</h2>
 * Built as a spike in report mode, it found dangling references at head in five of 24 live-harness runs; both causes
 * were fixed in the merge's rewind (design ledger, 2026-12-09), and a violation now fails the harness that found it.
 * {@code -Dvellum.wellformed=report} counts instead: per harness and rule, the first few printed and the counts in
 * {@code target/wellformed-summary.txt}, so a run says what breaks without stopping at the first.
 *
 * <h2>Uniqueness, and the one kind it does not check</h2>
 * References in a unique list are checked, and so are feature-map entries of a member EMF holds once — a reference
 * member, or an attribute member declared unique. Map keys are not checked here: the neutral model holds a map as a
 * {@code Map}, so a repeated key cannot be represented and the rule could never fire. On the wire a map is a list of
 * entries, so the browser tiers' oracle ({@code e2e/model-oracle.mjs}) checks keys there. Not yet covered: attribute
 * multiplicity and lower bounds.
 */
public final class WellFormedness {

    private WellFormedness() {
    }

    /** Which structural rules a model is held to. Feature names stand for features, as every policy here keys them. */
    public record Rules(ContainmentPolicy containment, boolean acyclic, Map<String, String> opposites,
                        Set<String> singleValued, Set<String> unique, Set<String> uniqueFeatureMapMembers) {

        public Rules {
            opposites = Map.copyOf(opposites);
            singleValued = Set.copyOf(singleValued);
            unique = Set.copyOf(unique);
            uniqueFeatureMapMembers = Set.copyOf(uniqueFeatureMapMembers);
        }
    }

    /**
     * The rules an Ecore metamodel states: its containment references, its {@code eOpposite} pairs, which references are
     * single-valued and which lists are unique. Cycles are checked; a harness that tolerates them says so itself.
     */
    public static Rules of(EPackage... packages) {
        Set<String> containment = new LinkedHashSet<>();
        Map<String, String> opposites = new LinkedHashMap<>();
        Set<String> single = new LinkedHashSet<>();
        Set<String> unique = new LinkedHashSet<>();
        Set<String> uniqueMembers = new LinkedHashSet<>();
        for (EPackage pkg : packages) {
            for (EClassifier classifier : pkg.getEClassifiers()) {
                if (!(classifier instanceof EClass c)) {
                    continue;
                }
                for (EStructuralFeature f : c.getEStructuralFeatures()) {
                    // A feature-map member — derived and transient, a view of its group — holds each value once when it
                    // is a reference, or an attribute declared unique; that is what EMF's own feature maps enforce.
                    if (ExtendedMetaData.INSTANCE.getGroup(f) != null && f.isUnique()) {
                        uniqueMembers.add(f.getName());
                    }
                    if (!(f instanceof EReference r) || r.isDerived() || r.isTransient()) {
                        continue;
                    }
                    if (r.getEReferenceType().getInstanceClass() == java.util.Map.Entry.class) {
                        // An EMap: Ecore declares it a containment of entry objects, which the neutral model stores
                        // as map cells. Its values are references, not children.
                        continue;
                    }
                    if (r.isContainment()) {
                        containment.add(r.getName());
                    }
                    if (r.getEOpposite() != null && !r.isContainer() && !r.isContainment()) {
                        opposites.put(r.getName(), r.getEOpposite().getName());
                    }
                    if (r.getUpperBound() == 1) {
                        single.add(r.getName());
                    } else if (r.isUnique()) {
                        unique.add(r.getName());
                    }
                }
            }
        }
        return new Rules(ContainmentPolicy.of(containment), true, opposites, single, unique, uniqueMembers);
    }

    /** Every rule {@code rules} holds the project to that it breaks, as one line each. */
    public static List<String> check(Project project, Rules rules) {
        List<String> out = new ArrayList<>();
        List<IntegrityConstraint> constraints = new ArrayList<>(List.of(new ReferentialIntegrityConstraint(),
                new SingleContainerConstraint(rules.containment())));
        if (rules.acyclic()) {
            constraints.add(new ContainmentAcyclicConstraint(rules.containment()));
        }
        for (IntegrityConstraint constraint : constraints) {
            for (IntegrityViolation v : constraint.check(project)) {
                out.add(constraint.name() + ": " + v.message());
            }
        }
        for (ModelElementId id : project.elementIds()) {
            ModelElement x = project.element(id);
            featureMapUniqueness(id, x, rules, out);
            for (Map.Entry<String, List<ModelElementId>> ref : x.allReferences().entrySet()) {
                String f = ref.getKey();
                List<ModelElementId> targets = ref.getValue();
                if (rules.singleValued().contains(f) && targets.size() > 1) {
                    out.add("single-valued: " + id.value() + "." + f + " holds " + names(targets));
                }
                if (rules.unique().contains(f) && new HashSet<>(targets).size() < targets.size()) {
                    out.add("unique: " + id.value() + "." + f + " repeats a target in " + names(targets));
                }
                String g = rules.opposites().get(f);
                if (g == null) {
                    continue;
                }
                for (ModelElementId y : targets) {
                    ModelElement partner = project.element(y);
                    if (partner != null && !partner.references(g).contains(id)) {
                        out.add("opposite: " + id.value() + "." + f + " names " + y.value() + " but " + y.value()
                                + "." + g + " = " + names(partner.references(g)));
                    }
                }
            }
        }
        return out;
    }

    /** The feature-map entries of {@code x} that repeat a (member, value) pair a unique member may hold once. */
    private static void featureMapUniqueness(ModelElementId id, ModelElement x, Rules rules, List<String> out) {
        for (Map.Entry<String, List<FeatureMapEntry>> map : x.allFeatureMaps().entrySet()) {
            Set<FeatureMapEntry> seen = new HashSet<>();
            for (FeatureMapEntry entry : map.getValue()) {
                if (rules.uniqueFeatureMapMembers().contains(entry.feature()) && !seen.add(entry)) {
                    out.add("feature-map-unique: " + id.value() + "." + map.getKey() + " repeats " + entry.feature()
                            + ":" + (entry.value().reference() != null ? entry.value().reference().value()
                                    : String.valueOf(entry.value().datatype())));
                }
            }
        }
    }

    /** {@link #check} of every version on the default branch, each line prefixed with the version's sequence. */
    public static List<String> everyVersion(RepositoryService service, String projectId, Rules rules) {
        List<String> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Version previous = null;
        for (Version version : service.getHistory(projectId, Branch.DEFAULT)) {
            for (String line : check(service.resolve(projectId, version.id()), rules)) {
                String body = line.substring(line.indexOf(':') + 2);
                if (seen.add(body) && previous != null) {
                    // First seen in this version: name its operations, the way the torture oracle names culprits.
                    line += "\n      introduced by v" + version.sequence() + ": "
                            + service.getChanges(projectId, previous.id(), version.id());
                }
                out.add("v" + version.sequence() + " " + line);
            }
            previous = version;
        }
        return out;
    }

    // ---- report mode ---------------------------------------------------------------------------------------------

    private static final Map<String, Map<String, int[]>> COUNTS = new TreeMap<>();
    private static final Map<String, Integer> PLACES = new TreeMap<>();
    private static final java.nio.file.Path SUMMARY = java.nio.file.Path.of("target", "wellformed-summary.txt");

    /**
     * Records one check by {@code harness} at {@code where}, clean or not: violations counted per rule, the first three
     * places per rule printed, and {@code target/wellformed-summary.txt} rewritten with every count so far. A violation
     * fails the caller, unless {@code -Dvellum.wellformed=report} asks only for the counts.
     */
    public static synchronized void observe(String harness, String where, List<String> violations) {
        PLACES.merge(harness, 1, Integer::sum);
        if (!violations.isEmpty() && !"report".equals(System.getProperty("vellum.wellformed"))) {
            throw new AssertionError(harness + ", " + where + ": not well formed:\n  "
                    + String.join("\n  ", violations.subList(0, Math.min(8, violations.size()))));
        }
        Map<String, int[]> byRule = COUNTS.computeIfAbsent(harness, h -> new TreeMap<>());
        Set<String> rulesHere = new LinkedHashSet<>();
        for (String v : violations) {
            String rule = rule(v);
            byRule.computeIfAbsent(rule, r -> new int[2])[0]++;
            rulesHere.add(rule);
        }
        for (String rule : rulesHere) {
            int[] c = byRule.get(rule);
            c[1]++; // places where the rule broke at least once
            if (c[1] <= 3) {
                String example = violations.stream().filter(v -> rule(v).equals(rule)).findFirst().orElseThrow();
                System.out.println("WELLFORMED " + harness + " | " + where + " | " + example);
            }
        }
        StringBuilder out = new StringBuilder();
        PLACES.forEach((h, places) -> {
            Map<String, int[]> rules = COUNTS.getOrDefault(h, Map.of());
            if (rules.isEmpty()) {
                out.append(h).append(" | clean | ").append(places).append(" places\n");
            }
            rules.forEach((rule, c) -> out.append(h).append(" | ").append(rule).append(" | ").append(c[0])
                    .append(" violations in ").append(c[1]).append(" of ").append(places).append(" places\n"));
        });
        try {
            java.nio.file.Files.createDirectories(SUMMARY.getParent());
            java.nio.file.Files.writeString(SUMMARY, out.toString());
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private static String rule(String line) {
        String body = line.startsWith("v") && line.indexOf(' ') > 0 ? line.substring(line.indexOf(' ') + 1) : line;
        return body.substring(0, body.indexOf(':'));
    }

    private static List<String> names(List<ModelElementId> ids) {
        return ids.stream().map(ModelElementId::value).toList();
    }
}
