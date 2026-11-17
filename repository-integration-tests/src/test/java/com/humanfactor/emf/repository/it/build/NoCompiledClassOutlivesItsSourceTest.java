package com.humanfactor.emf.repository.it.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * <b>Every {@code .class} in a module's {@code target/classes} must still have a {@code .java} behind it.</b>
 * A class whose source has been deleted or moved is a <em>ghost</em>, and it goes on being graded as real code.
 *
 * <h2>The defects this pins, all three of them from one day</h2>
 * Moving a class is the ordinary way to make a ghost: the new output appears, the old output is never swept, and
 * {@code mvn install} does not remove it. ADR 0020 moved a lot of classes, and the same condition produced
 * three different failures on other people's machines while this container was green:
 *
 * <ul>
 *   <li><b>A build that would not compile.</b> {@code EmfElementIcons}' javadoc named a pre-move package in an
 *       {@code @link}. On a clean build that is a warning; over output holding the ghost of
 *       {@code ElementTypeIcons} — in a bundle that no longer exports its package — it is an
 *       <i>access-restriction error</i>.</li>
 *   <li><b>A guard that reported a defect that did not exist.</b>
 *       {@code DisplayThreadTransportCallsTest} found <em>two</em> {@code MergeWizard}s and named the moved one
 *       as a second unacknowledged caller of {@code IWizardContainer#run}. The call graph had read a ghost and
 *       the failure message was about wizards, not about stale output.</li>
 *   <li><b>And 24 errors with a third shape</b>, {@code NoClassDefFound …ConformanceTest$1} — anonymous classes
 *       missing beside outer classes that were present, which is the same partially-swept output seen from the
 *       other side.</li>
 * </ul>
 *
 * <h2>Why {@code CompiledOutput.requireFresh} cannot see this</h2>
 * That check compares a module's <b>newest</b> class against its <b>newest</b> source. A ghost is older than
 * everything, so the comparison passes with the stale file sitting there. CLAUDE.md already records that guard
 * as narrower than its name for the <em>dependency</em> case; this is a second blind spot, and the one that
 * three incidents went through. The two are complementary: freshness asks whether the output is current,
 * this asks whether it is <em>real</em>.
 *
 * <h2>Why the module list is globbed rather than taken from the reactor</h2>
 * {@link SerializableScan#allDeclaredModules} reads the root POM and <b>excludes anything declared inside a
 * {@code <profile>}</b> — which is every Tycho bundle, because {@code repository-rcp}'s modules live in the
 * {@code tycho} profile. The reported ghost was in {@code com.vellum.workbench.ui}, one of those. Using the
 * reactor list would have produced a guard that could not see the defect it was written for.
 *
 * <h2>The inverse is now a guard too, and this note used to say it could not be</h2>
 * This file's own *what this cannot say* read: *"it does not detect the inverse, a source whose classes are
 * missing… an abstract class legitimately produces no {@code $1}, so 'every source has its classes' has no
 * clean form."* That was right about <em>sources</em> and wrong about the question. A compiled class names its
 * own auxiliaries in its {@code InnerClasses} attribute — the same list the JVM resolves against — so asking
 * the bytecode instead of the source turns it into an equality.
 * {@code EveryCompiledClassHasTheAuxiliariesItNamesTest} is that check, written after the condition had been
 * reported three times. The two guards are complementary and neither subsumes the other: this one asks whether
 * compiled output is <b>real</b>, that one whether it is <b>complete</b>.
 *
 * <h2>The floor is not decoration, and this file is why</h2>
 * The first version of this scan was written as a throwaway probe and reported <i>"no unmatched class files
 * anywhere"</i> across 35 modules. It had scanned <b>zero</b> class files: it took {@code .parent} of each
 * {@code target/classes} path, which is {@code target}, and then looked for {@code target/target/classes},
 * which does not exist. A clean verdict from a scan that reached nothing — exactly the shape
 * {@code SerialVersionUidPinnedTest}'s floor exists for, discovered by planting a ghost and watching the probe
 * not find it. {@link #FEWEST_PLAUSIBLE_CLASS_FILES} is that mistake, written down.
 */
class NoCompiledClassOutlivesItsSourceTest {

    /**
     * A floor on the walk, because a scan that reaches nothing reports every module as clean.
     *
     * <p>Far below the real figure (1885 at the commit that added this), and guarding a zero rather than a
     * number — see the class note for the probe that printed a clean result from an empty walk.
     */
    private static final int FEWEST_PLAUSIBLE_CLASS_FILES = 800;

    /** And a floor on the modules, which catches a glob that matched one module instead of the tree. */
    private static final int FEWEST_PLAUSIBLE_MODULES = 10;

    @Test
    void everyCompiledClassStillHasTheSourceItWasCompiledFrom() throws IOException {
        List<Path> modules = modulesWithCompiledOutput();
        assertTrue(modules.size() >= FEWEST_PLAUSIBLE_MODULES,
                "found only " + modules.size() + " modules with compiled output, under the floor of "
                        + FEWEST_PLAUSIBLE_MODULES + "; the glob is wrong and a short list makes this check "
                        + "pass by looking at almost nothing");

        int scanned = 0;
        TreeMap<String, TreeSet<String>> ghosts = new TreeMap<>();
        for (Path module : modules) {
            List<Path> sourceRoots = sourceRootsOf(module);
            Path classes = module.resolve("target").resolve("classes");
            try (Stream<Path> walk = Files.walk(classes)) {
                for (Path classFile : walk.filter(p -> p.getFileName().toString().endsWith(".class")).toList()) {
                    scanned++;
                    Path wanted = sourceOf(classes.relativize(classFile));
                    if (sourceRoots.stream().noneMatch(root -> Files.exists(root.resolve(wanted)))) {
                        ghosts.computeIfAbsent(relative(module), m -> new TreeSet<>())
                                .add(wanted.toString().replace('\\', '/'));
                    }
                }
            }
        }

        assertTrue(scanned >= FEWEST_PLAUSIBLE_CLASS_FILES,
                "walked only " + scanned + " class files, under the floor of " + FEWEST_PLAUSIBLE_CLASS_FILES
                        + ". The walk is not reaching the compiled output, and an empty walk reports every "
                        + "module as clean — which is what the first version of this scan did");

        assertEquals(new TreeMap<>(), ghosts,
                "these modules hold compiled classes whose source is gone — ghosts from a move or a delete, "
                        + "and they are graded as real code by every scan that reads bytecode. `mvn install` "
                        + "does NOT remove them; only a clean build does:\n"
                        + "  mvn -B -ntp clean install -DskipTests\n"
                        + "  mvn -B -ntp -DskipTests -Ptycho -f repository-rcp/pom.xml clean verify\n"
                        + "(the second line is the workbench, which is Tycho-only and whose output a plain "
                        + "clean does not reach). Neither line reaches a module outside both reactors — a "
                        + "profile-only module, or a standalone tool such as repository-rcp/emf-codegen — and "
                        + "the one remedy that reaches every module is deleting its output. For exactly the "
                        + "modules named here:\n"
                        + ghosts.keySet().stream().map(m -> "  delete " + m + "/target\n")
                                .collect(Collectors.joining())
                        + "Ghost classes, by module:\n  " + ghosts);
    }

    // -------------------------------------------------------------------------------------------------------------

    /**
     * The source file a class file was compiled from: {@code a/b/Foo$1.class} and {@code a/b/Foo$Bar.class}
     * both come from {@code a/b/Foo.java}, and {@code package-info}/{@code module-info} map to themselves.
     */
    private static Path sourceOf(Path classFileRelativeToOutput) {
        String name = classFileRelativeToOutput.getFileName().toString();
        String outer = name.substring(0, name.length() - ".class".length());
        int nested = outer.indexOf('$');
        if (nested >= 0) {
            outer = outer.substring(0, nested);
        }
        Path parent = classFileRelativeToOutput.getParent();
        Path source = Path.of(outer + ".java");
        return parent == null ? source : parent.resolve(source);
    }

    /**
     * Where a module's {@code .java} files live: Maven's layout, Tycho's, anything generated, and any root the
     * module's own POM adds through {@code build-helper-maven-plugin}'s {@code add-source}.
     *
     * <p>A module with compiled output and none of these roots has every class reported as a ghost, which is
     * loud and correct: this file would rather refuse a layout it does not understand than quietly skip it.
     *
     * <p><b>The declared roots were missing until a Windows workspace reported 133 ghosts that were not.</b>
     * {@code vellum-engine-mergecore} copies the browser-safe closure of {@code repository-core} and
     * {@code repository-client} into {@code target/browser-src} and adds that as a source root for J2CL. It also
     * sets {@code maven.main.skip}, so Maven never writes a {@code target/classes} there and this guard never saw
     * the module. An IDE that imports it (m2e honours the added root and ignores the skip) compiles the copies
     * into {@code target/classes}, and every one of them read as a class whose source was gone. They had
     * sources, in a root the POM states. {@code vellum-sdk-emf-swt-editor}'s {@code src/swt/java} is the same
     * shape, unexercised. Reading the POM's declaration rather than listing either directory here keeps a third
     * such module from repeating it.
     */
    private static List<Path> sourceRootsOf(Path module) throws IOException {
        List<Path> roots = new ArrayList<>();
        for (String candidate : List.of("src/main/java", "src")) {
            Path root = module.resolve(candidate);
            if (Files.isDirectory(root)) {
                roots.add(root);
            }
        }
        Path generated = module.resolve("target").resolve("generated-sources");
        if (Files.isDirectory(generated)) {
            try (Stream<Path> kinds = Files.list(generated)) {
                kinds.filter(Files::isDirectory).forEach(roots::add);
            }
        }
        roots.addAll(declaredSourceRoots(module));
        return roots;
    }

    /**
     * The roots {@code module}'s POM adds with {@code build-helper-maven-plugin}'s {@code add-source} goal,
     * resolved through that POM's own {@code <properties>} and Maven's two directory properties.
     *
     * <p>Only {@code add-source} executions: an {@code add-test-source} root compiles to {@code test-classes},
     * which this guard does not read. A root whose expression does not resolve here is left out rather than
     * guessed, so its classes are reported, which is the loud outcome {@link #sourceRootsOf} prefers.
     */
    static List<Path> declaredSourceRoots(Path module) throws IOException {
        Path pom = module.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return List.of();
        }
        String xml = Files.readString(pom);
        Map<String, String> properties = new HashMap<>();
        properties.put("project.basedir", module.toString());
        properties.put("basedir", module.toString());
        properties.put("project.build.directory", module.resolve("target").toString());
        Matcher block = Pattern.compile("(?s)<properties>(.*?)</properties>").matcher(xml);
        if (block.find()) {
            Matcher property = Pattern.compile("<([\\w.-]+)>([^<]*)</\\1>").matcher(block.group(1));
            while (property.find()) {
                properties.putIfAbsent(property.group(1), property.group(2).trim());
            }
        }
        List<Path> roots = new ArrayList<>();
        Matcher plugin = Pattern.compile("(?s)<artifactId>build-helper-maven-plugin</artifactId>(.*?)</plugin>")
                .matcher(xml);
        while (plugin.find()) {
            Matcher execution = Pattern.compile("(?s)<execution>(.*?)</execution>").matcher(plugin.group(1));
            while (execution.find()) {
                if (!execution.group(1).contains("<goal>add-source</goal>")) {
                    continue;
                }
                Matcher source = Pattern.compile("<source>([^<]+)</source>").matcher(execution.group(1));
                while (source.find()) {
                    String resolved = interpolate(source.group(1).trim(), properties);
                    if (!resolved.contains("${")) {
                        roots.add(module.resolve(resolved).normalize());
                    }
                }
            }
        }
        return roots;
    }

    /** {@code ${name}} replaced from {@code properties}, repeatedly, so a property defined by another resolves. */
    private static String interpolate(String expression, Map<String, String> properties) {
        String value = expression;
        for (int depth = 0; depth < 10 && value.contains("${"); depth++) {
            Matcher reference = Pattern.compile("\\$\\{([^}]+)}").matcher(value);
            StringBuilder next = new StringBuilder();
            while (reference.find()) {
                String replacement = properties.get(reference.group(1));
                reference.appendReplacement(next,
                        Matcher.quoteReplacement(replacement != null ? replacement : reference.group()));
            }
            reference.appendTail(next);
            if (next.toString().equals(value)) {
                break;
            }
            value = next.toString();
        }
        return value;
    }

    /**
     * Every module directory holding {@code target/classes}, at the two depths this tree uses.
     *
     * <p>Globbed rather than read from the reactor, for the reason in the class note: the reactor list omits
     * profile-declared modules, which is every Tycho bundle and therefore the one where the reported ghost was.
     */
    private static List<Path> modulesWithCompiledOutput() throws IOException {
        Path root = repoRoot();
        TreeSet<Path> modules = new TreeSet<>();
        // Depth 3 reaches `<module>/target/classes`, depth 4 `repository-rcp/<bundle>/target/classes`. Nothing
        // in this tree nests a module deeper, and a bounded walk keeps this off target/ trees it has no
        // business reading.
        try (Stream<Path> tree = Files.walk(root, 4)) {
            tree.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().equals("classes"))
                    .filter(p -> p.getParent() != null && p.getParent().getFileName().toString().equals("target"))
                    .forEach(classes -> modules.add(classes.getParent().getParent()));
        }
        return new ArrayList<>(modules);
    }

    private static String relative(Path module) {
        return repoRoot().relativize(module).toString().replace('\\', '/');
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
