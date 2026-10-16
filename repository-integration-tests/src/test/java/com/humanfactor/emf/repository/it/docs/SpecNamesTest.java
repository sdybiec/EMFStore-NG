package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every type this repository's specification names must resolve to something — a declaration on disk, a
 * documented framework it delegates to, or an explicit admission that it was never built.
 *
 * <p>The audit sweep found the specification naming <b>twenty-five</b> types with no declaration behind them.
 * Nearly all were legitimate: EMF and JDK platform types, Cambium's and Tessera's, the fixture metamodel of
 * Appendix B. Two were drift — {@code AlwaysTrueCDStrategy} and {@code FineGrainedCDStrategy} shipped as
 * {@code AlwaysTrueConflictStrategy} and {@code FineGrainedConflictStrategy}, and the specification kept the
 * names they were designed under across nine mentions, including the §16 default column.
 *
 * <p>One was neither. {@code OperationMigrator} is the single extension point of §16 with no implementation —
 * §13.5 spends a hundred lines on it in the present tense, Appendix B works it through as a fixture, and
 * nothing distinguished any of that from the nineteen seams a reader can open. A specification whose sections
 * are uniformly written as though built is not wrong section by section; it is unusable as a guide to what
 * exists. So §13.5 now says so in its heading, and this test keeps the admission true.
 *
 * <p><b>Both directions.</b> A list of what is absent rots exactly like a list of what is present: the day
 * someone implements {@code OperationMigrator}, the specification's "designed, not built" table becomes the
 * new lie. {@link #nothingOnTheAbsentListStillMissingIsActuallyPresent()} fails then too.
 *
 * <p>Names are matched against <em>declarations</em>, not filenames, because a nested type has no file of its
 * own — one of the ways this repository's name index has lied before.
 */
@Tag("docs")
class SpecNamesTest {

    private static final Path SPEC = Path.of("docs/EMFStore-NG-Specification.md");

    /** Backticked identifiers shaped like a Java type. Short and all-caps forms are prose, not types. */
    private static final Pattern TYPE_NAME = Pattern.compile("`([A-Z][A-Za-z0-9]*)(?:<[^`]*>)?`");

    private static final Pattern DECLARATION =
            Pattern.compile("\\b(?:class|interface|enum|record|@interface)\\s+([A-Z][A-Za-z0-9_]*)");

    /** Types belonging to a platform or a sibling framework, which this repository consumes but never declares. */
    private static final Map<String, String> EXTERNAL = new LinkedHashMap<>();

    /** Entities that exist only as concepts — the specification draws them, the implementation spells them out. */
    private static final Map<String, String> CONCEPTUAL = new LinkedHashMap<>();

    /**
     * Types the specification describes that were never implemented. Every entry here must also be admitted in
     * the specification's own prose — see {@link #theSpecificationAdmitsWhatItNeverBuilt()}.
     */
    private static final Map<String, String> DESIGNED_NOT_BUILT = new LinkedHashMap<>();

    static {
        EXTERNAL.put("Diagnostician", "EMF — org.eclipse.emf.ecore.util; §14.1 names it as the more thorough instrument the Ecore conformance validator is deliberately not");
        EXTERNAL.put("EAnnotation", "EMF — org.eclipse.emf.ecore");
        EXTERNAL.put("EClass", "EMF — org.eclipse.emf.ecore");
        EXTERNAL.put("EObject", "EMF — org.eclipse.emf.ecore; §14.1 contrasts interpreting a metamodel as data with materialising the project as these");
        EXTERNAL.put("EditingDomain", "EMF Edit — org.eclipse.emf.edit.domain");
        EXTERNAL.put("Notification", "EMF — org.eclipse.emf.common.notify");
        EXTERNAL.put("NotificationFilter", "EMF — org.eclipse.emf.common.notify");
        EXTERNAL.put("ResourceSet", "EMF — org.eclipse.emf.ecore.resource");
        EXTERNAL.put("ResourceSetListener", "EMF Transaction — org.eclipse.emf.transaction");
        EXTERNAL.put("TransactionalEditingDomain", "EMF Transaction — org.eclipse.emf.transaction");
        EXTERNAL.put("URIHandler", "EMF — org.eclipse.emf.ecore.resource");
        EXTERNAL.put("Runtime", "JDK — java.lang");
        EXTERNAL.put("EModel", "Cambium (com.humanfactor.emf.emodel), spec §13.4");
        EXTERNAL.put("EModelEvolution", "Cambium (com.humanfactor.emf.emodel), spec §13.4");
        EXTERNAL.put("Migrator", "Cambium (com.humanfactor.emf.emodel), spec §13.4");
        EXTERNAL.put("UpgradingResourceSet", "Cambium (com.humanfactor.emf.emodel), spec §13.4");
        EXTERNAL.put("VersionCopier", "Cambium (com.humanfactor.emf.emodel), spec §13.4");
        EXTERNAL.put("BatchUpgradeCli", "Cambium's bulk-upgrade CLI (emodel:batch-upgrade), spec §13.4");
        EXTERNAL.put("ModelAccessStrategy", "Tessera (com.humanfactor.emf.partitioning), spec §14.4");

        CONCEPTUAL.put("Author", "an EClass of Appendix B's worked fixture metamodel, not a repository type");
        CONCEPTUAL.put("SingleRef", "operation-taxonomy shorthand in the Appendix A cheat sheet");
        CONCEPTUAL.put("ProjectHistory",
                "a §4.3 class-diagram aggregate. The implementation keys it by projectId through "
                        + "PersistenceProvider rather than materialising a class; ProjectHistoryBundle carries "
                        + "the name where it is serialised");

        DESIGNED_NOT_BUILT.put("OperationMigrator",
                "spec §13.5 — full-fidelity operation-history migration. The one extension point of §16 with "
                        + "no implementation; §13.4's snapshot upgrade + re-baseline (MigrationStrategy, "
                        + "MigrationService) is what runs");
    }

    @Test void everyTypeNamedInTheSpecificationResolves() {
        Set<String> declared = declaredTypes();
        List<String> unresolved = new ArrayList<>();
        for (String name : typeNamesInTheSpec()) {
            if (declared.contains(name)
                    || EXTERNAL.containsKey(name)
                    || CONCEPTUAL.containsKey(name)
                    || DESIGNED_NOT_BUILT.containsKey(name)) {
                continue;
            }
            unresolved.add(name);
        }
        assertTrue(unresolved.isEmpty(),
                unresolved.size() + " type(s) named in " + SPEC + " resolve to nothing. Either the type was "
                        + "renamed and the specification kept the old name (the usual cause — "
                        + "AlwaysTrueCDStrategy and FineGrainedCDStrategy were exactly this), or it belongs "
                        + "on one of this test's lists with the reason stated:\n  "
                        + String.join("\n  ", unresolved));
    }

    /**
     * The absent lists must not outlive what they describe. If a type listed as external, conceptual or
     * never-built acquires a declaration here, the entry has become the stale claim.
     */
    @Test void nothingOnTheAbsentListStillMissingIsActuallyPresent() {
        Set<String> declared = declaredTypes();
        List<String> contradicted = new ArrayList<>();
        record Listed(String list, Map<String, String> entries) { }
        for (Listed listed : List.of(new Listed("EXTERNAL", EXTERNAL),
                                     new Listed("CONCEPTUAL", CONCEPTUAL),
                                     new Listed("DESIGNED_NOT_BUILT", DESIGNED_NOT_BUILT))) {
            for (Map.Entry<String, String> e : listed.entries().entrySet()) {
                if (declared.contains(e.getKey())) {
                    contradicted.add(listed.list() + " lists " + e.getKey() + " as absent (\"" + e.getValue()
                            + "\"), but this repository declares it");
                }
            }
        }
        assertTrue(contradicted.isEmpty(),
                "a list of what does not exist rots exactly like a list of what does. Remove the entry — and "
                        + "if it was DESIGNED_NOT_BUILT, drop the specification's \"designed, not built\" "
                        + "markers for it too:\n  " + String.join("\n  ", contradicted));
    }

    /** Every never-built type must be admitted in the specification itself, not only in this test. */
    @Test void theSpecificationAdmitsWhatItNeverBuilt() {
        String spec = read(repoRoot().resolve(SPEC));
        List<String> silent = new ArrayList<>();
        for (String name : DESIGNED_NOT_BUILT.keySet()) {
            if (!spec.contains(name)) {
                silent.add(name + " is on the never-built list but the specification no longer mentions it — "
                        + "drop the entry");
            }
        }
        assertTrue(spec.contains("designed, not built") || spec.contains("Designed, not built"),
                SPEC + " must carry the marker that says which of its sections describe unbuilt design. "
                        + "Without it every section reads as shipped behaviour, which is how §13.5 spent "
                        + "its life being mistaken for one.");
        assertTrue(silent.isEmpty(), String.join("\n  ", silent));
    }

    // ---- parsing ----------------------------------------------------------------------------------------------

    private static Set<String> typeNamesInTheSpec() {
        Set<String> names = new TreeSet<>();
        Matcher m = TYPE_NAME.matcher(read(repoRoot().resolve(SPEC)));
        while (m.find()) {
            String n = m.group(1);
            if (n.length() > 3 && !n.equals(n.toUpperCase())) {      // SHOUTY forms are protocol constants, not types
                names.add(n);
            }
        }
        assertTrue(names.size() > 50, "expected the specification to name types, found " + names.size());
        return names;
    }

    /** Declared types, not file names — a nested type has no file, and the name index has lied about that. */
    private static Set<String> declaredTypes() {
        Set<String> declared = new LinkedHashSet<>();
        for (Path source : javaSources()) {
            Matcher m = DECLARATION.matcher(read(source));
            while (m.find()) {
                declared.add(m.group(1));
            }
        }
        assertTrue(declared.size() > 500, "expected to find the declarations, found " + declared.size());
        return declared;
    }

    // ---- the filesystem ---------------------------------------------------------------------------------------

    private static List<Path> javaSources() {
        try (Stream<Path> tree = Files.walk(repoRoot())) {
            return tree.filter(p -> p.getFileName().toString().endsWith(".java"))
                    .filter(p -> !RepoPaths.isBuildOutput(p))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot walk the repository", e);
        }
    }

    private static Path repoRoot() {
        try {
            // …/repository-integration-tests/target/test-classes → the repo root is three parents up.
            Path testClasses = Path.of(
                    SpecNamesTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return testClasses.getParent().getParent().getParent();
        } catch (java.net.URISyntaxException e) {
            throw new IllegalStateException("cannot locate the test-classes directory", e);
        }
    }

    private static String read(Path p) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + p, e);
        }
    }
}
