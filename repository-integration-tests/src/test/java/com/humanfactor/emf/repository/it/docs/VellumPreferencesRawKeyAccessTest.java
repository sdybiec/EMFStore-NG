package com.humanfactor.emf.repository.it.docs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code VellumPreferences} says the typed accessors are the only way the workbench reads or writes a setting.
 * This is the test that makes that true.
 *
 * <p><b>Why it lives here and not in the RCP tree.</b> {@code repository-rcp} is Tycho and builds only under the
 * {@code tycho} profile against a pinned Eclipse target platform, so a guard placed there would not run in the
 * ordinary reactor — which is the same failure mode as having no guard. This one reads the bundle's sources as text,
 * the way the sibling doc guards in this package read Markdown, so it runs on every build.
 *
 * <p><b>Why it exists.</b> The class javadoc asserted the rule while six raw-key reads were live, in three files. The
 * scan for public methods with no call site is what surfaced it, and only partly: it saw the two accessors that had
 * been left with <em>zero</em> callers ({@code isRealtimeEnabled}, {@code getAdmission}), because those settings had
 * no other reader. The four in {@code ConnectDialog} were invisible to it — {@code getHost()} and friends still had
 * callers elsewhere, so nothing looked dead. <b>A dead-code sweep sees a bypassed accessor only where the bypass is
 * total.</b> Following the invariant the two orphans belonged to is what found the rest, and that is the general
 * move: a dead public method is often the visible corner of a rule that has stopped holding.
 */
class VellumPreferencesRawKeyAccessTest {

    private static final Path UI_SRC =
            Path.of("..", "repository-rcp", "com.vellum.workbench.ui", "src", "com", "vellum", "workbench", "ui");

    /**
     * The two files allowed to pair the store with a raw key: {@code VellumPreferences} itself (it <em>is</em> the
     * typed layer) and {@code VellumPreferenceInitializer} (seeding {@code DefaultScope} has no typed form — the
     * accessors read defaults, they cannot install them).
     */
    private static final List<String> EXEMPT = List.of("VellumPreferences.java", "VellumPreferenceInitializer.java");

    /** {@code store().getFoo(VellumPreferences.KEY)} / {@code prefs.setValue(VellumPreferences.KEY, …)}. */
    private static final Pattern RAW_KEY_ACCESS =
            Pattern.compile("\\.(get|set)[A-Za-z]*\\(\\s*(?:VellumPreferences\\.)?([A-Z][A-Z0-9_]{2,})\\s*[,)]");

    /** Key constants declared by {@code VellumPreferences} — the names that make an access "by raw key". */
    private static List<String> keyConstants() throws IOException {
        String src = Files.readString(UI_SRC.resolve("preferences/VellumPreferences.java"), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("public static final String ([A-Z][A-Z0-9_]+)\\s*=\\s*\"vellum\\.").matcher(src);
        List<String> keys = new ArrayList<>();
        while (m.find()) {
            keys.add(m.group(1));
        }
        return keys;
    }

    @Test
    void theTypedAccessorsAreTheOnlyWayTheWorkbenchReadsOrWritesASetting() throws IOException {
        List<String> keys = keyConstants();
        // Anti-vacuity: if the constant scrape broke, every file below would pass for the wrong reason.
        assertTrue(keys.size() >= 15, "expected the preference keys to be discovered, found " + keys);
        assertTrue(keys.contains("REALTIME_ENABLED") && keys.contains("SERVER_HOST"), "keys: " + keys);

        List<String> violations = new ArrayList<>();
        try (Stream<Path> tree = Files.walk(UI_SRC)) {
            for (Path java : tree.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (EXEMPT.contains(java.getFileName().toString())) {
                    continue;
                }
                String src = Files.readString(java, StandardCharsets.UTF_8);
                Matcher m = RAW_KEY_ACCESS.matcher(src);
                while (m.find()) {
                    if (keys.contains(m.group(2))) {
                        violations.add(java.getFileName() + ": " + m.group().trim());
                    }
                }
            }
        }

        assertEquals(List.of(), violations,
                "these read or write a preference by raw key instead of through a typed VellumPreferences accessor; "
                        + "add the accessor if it is missing (see that class's javadoc)");
    }

    /**
     * The exemption list is not a place to hide. Both entries must exist, so a file cannot be renamed out of the
     * scan and silently stay exempt.
     */
    @Test
    void everyExemptFileExists() {
        for (String exempt : EXEMPT) {
            assertTrue(Files.exists(UI_SRC.resolve("preferences").resolve(exempt)),
                    "exempt file no longer exists, so the exemption is stale: " + exempt);
        }
    }
}
