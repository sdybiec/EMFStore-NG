package com.humanfactor.emf.repository.it.build;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Only the promised package tells a resolver it is promised.</b> An OSGi importer's version range is derived
 * from the version an export states, so the export version is where an adopter's tooling reads this project's
 * promise. {@code com.vellum.ui.host} is promised (ADR 0020) and exports at {@code 1.0.0}, so importers get
 * {@code [1.0,2)}; every other package exports at {@code 0.0.0}, so importers get {@code [0.0,1)}: no promise.
 *
 * <p>Decided at the 1.0.0 release. Until then the unpromised packages exported at their bundle's version, 0.2.x,
 * which said "no promise" by being below 1. A bump to 1.0.0 would have made every one of them read like the
 * promised one, roughly 4,600 public members against seven, and nothing would have said so: the release gate asks
 * whether versions agree, the published-API guard asks whether signatures moved, and neither reads an export
 * version. This reads the manifests bnd generated, for every module the build gives one.
 */
class OnlyThePromisedPackageCarriesAMajorVersionTest {

    /** The one promised package, and the version its promise is stated at. */
    private static final String PROMISED = "com.vellum.ui.host";
    private static final String PROMISED_VERSION = "1.0.0";

    /** What every other export states: the major version that promises nothing. */
    private static final String UNPROMISED_VERSION = "0.0.0";

    private static final String BND = "<artifactId>bnd-maven-plugin</artifactId>";

    /** Far below the real figures; a scan that found almost nothing would agree with anything. */
    private static final int FEWEST_PLAUSIBLE_BUNDLES = 5;
    private static final int FEWEST_PLAUSIBLE_EXPORTS = 40;

    @Test
    void thePromisedPackageExportsAtOneAndEveryOtherAtZero() throws IOException {
        Map<String, String> exports = new TreeMap<>(); // package -> version, across every bnd-built module
        List<String> unbuilt = new ArrayList<>();
        int bundles = 0;
        for (Path module : bndModules()) {
            Path manifest = module.resolve("target/classes/META-INF/MANIFEST.MF");
            if (!Files.exists(manifest)) {
                unbuilt.add(repoRoot().relativize(module).toString());
                continue;
            }
            bundles++;
            exports.putAll(exportsOf(manifest));
        }
        assertEquals(List.of(), unbuilt, "these modules build a bnd manifest and have none on disk, so their exports "
                + "were not read; build them first (mvn -B -ntp install -DskipTests)");
        assertTrue(bundles >= FEWEST_PLAUSIBLE_BUNDLES && exports.size() >= FEWEST_PLAUSIBLE_EXPORTS,
                "read only " + bundles + " bundle(s) and " + exports.size() + " export(s); the scan stopped finding "
                        + "what it is about, and a check over nothing passes");

        assertEquals(PROMISED_VERSION, exports.get(PROMISED),
                PROMISED + " is the promised package and must say so where a resolver reads it");
        List<String> claimingAPromise = new ArrayList<>();
        exports.forEach((pkg, version) -> {
            if (!pkg.equals(PROMISED) && !version.equals(UNPROMISED_VERSION)) {
                claimingAPromise.add(pkg + " exports at " + version);
            }
        });
        assertEquals(List.of(), claimingAPromise, "these packages are not promised (ADR 0020) and export at a version "
                + "an importer will read as one. Export them at vellum.unpromised.package.version, or, if this is "
                + "a decision to promise them, make it in published-api-promise.txt and here, not in a bnd line");
    }

    /** Every module whose pom runs bnd, found from the poms rather than listed. */
    private static List<Path> bndModules() throws IOException {
        Path root = repoRoot();
        List<Path> modules = new ArrayList<>();
        try (Stream<Path> poms = Files.walk(root, 3)) {
            for (Path pom : poms.filter(p -> p.getFileName().toString().equals("pom.xml")).toList()) {
                Path module = pom.getParent();
                if (module.equals(root) || module.toString().contains("/target/") || module.toString().contains("node_modules")) {
                    continue; // the root only declares bnd in pluginManagement
                }
                if (Files.readString(pom, StandardCharsets.UTF_8).contains(BND)) {
                    modules.add(module);
                }
            }
        }
        return modules;
    }

    /** {@code Export-Package} as package to version, reading quoted directives as one clause. */
    private static Map<String, String> exportsOf(Path manifest) throws IOException {
        String unfolded = Files.readString(manifest, StandardCharsets.UTF_8).replace("\r\n", "\n").replace("\n ", "");
        Map<String, String> exports = new TreeMap<>();
        for (String line : unfolded.split("\n")) {
            if (!line.startsWith("Export-Package:")) {
                continue;
            }
            for (String clause : clauses(line.substring("Export-Package:".length()))) {
                String pkg = clause.split(";")[0].trim();
                Matcher version = Pattern.compile(";version=\"?([^\";,]+)").matcher(clause);
                exports.put(pkg, version.find() ? version.group(1) : UNPROMISED_VERSION); // OSGi's default is 0.0.0
            }
        }
        return exports;
    }

    private static List<String> clauses(String header) {
        List<String> out = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (char c : header.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            }
            if (c == ',' && !quoted) {
                out.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        if (!current.isEmpty()) {
            out.add(current.toString());
        }
        return out;
    }

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        return here.getFileName().toString().equals("repository-integration-tests") ? here.getParent() : here;
    }
}
