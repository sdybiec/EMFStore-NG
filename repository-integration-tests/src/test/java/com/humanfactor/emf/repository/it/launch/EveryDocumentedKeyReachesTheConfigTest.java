package com.humanfactor.emf.repository.it.launch;

import com.humanfactor.emf.repository.config.ConfigSource;
import com.humanfactor.emf.repository.config.VellumConfigKeys;
import com.humanfactor.emf.repository.launch.ServerLauncher;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every key in {@link VellumConfigKeys} changes something when it is set.</b>
 *
 * <h2>The failure this exists for, which this repository has already had</h2>
 *
 * {@code SnapshotCacheWiringTest} opens by describing it exactly: *"the snapshot-cache tier, which four
 * documented config keys configured and nothing built"* — four keys in the schema, defaulted, documented in
 * {@code docs/config-reference.md} as live settings, and the launcher never constructed the factory that read
 * them. Setting any of them did nothing at all, and nothing said so.
 *
 * <p>That was found by hand, years of commits later. **This finds the next one mechanically**, and it is the
 * generalisation of a scan that produced two findings in one day by pointing at places to look: a key that
 * reaches nothing cannot change {@code ServerLauncher.Config}, so setting it and comparing is the whole test.
 *
 * <h2>Why this shape rather than a key-to-field table</h2>
 *
 * The obvious test asserts each key lands in its own accessor, which means writing the key-to-field mapping
 * down a second time — and <b>a duplicated mapping is a thing that drifts</b>, which is the failure this
 * project has recorded five times under other names. Comparing a {@code Config} built with the key against one
 * built without it needs no mapping at all: it asks only whether the key is read anywhere, which is precisely
 * the question "configured and nothing built" is about.
 *
 * <h2>What it does not prove, which is the larger half</h2>
 *
 * **That a key reaches {@code Config} is not that it reaches an effect.** Four wires found in this session —
 * the crypto-shred reaching the snapshot cache, the reuse profiler reaching the metrics, the speculation flag
 * mounting its channel, the request ceiling reaching the server — were all keys that reached {@code Config}
 * perfectly well and then stopped. This guard would have caught none of them, and it is not a substitute for
 * the composition tests that did. It covers the first link only, and it covers every key.
 */
class EveryDocumentedKeyReachesTheConfigTest {

    /** Values chosen to be non-default for some key of each type; the first that changes anything wins. */
    private static final List<String> PROBES = List.of("7", "true", "9s", "/tmp/vellum-probe", "jetty");

    @Test
    void everyKeyChangesTheConfigWhenSet() throws Exception {
        ServerLauncher.Config base = config(Map.of());
        List<String> inert = new ArrayList<>();

        for (String key : documentedKeys()) {
            boolean changed = false;
            for (String probe : PROBES) {
                try {
                    if (!config(Map.of(key, probe)).toString().equals(base.toString())) {
                        changed = true;
                        break;
                    }
                } catch (RuntimeException refused) {
                    // A key that REFUSES a malformed value is reading it, which is all this asks.
                    changed = true;
                    break;
                }
            }
            if (!changed) {
                inert.add(key);
            }
        }

        assertEquals(List.of(), inert,
                "these keys are declared in VellumConfigKeys and change nothing in ServerLauncher.Config "
                        + "whatever they are set to, so an operator setting one gets silence. That is the "
                        + "defect SnapshotCacheWiringTest was written for -- four documented keys that "
                        + "configured something the launcher never built. Either wire the key, or delete it "
                        + "from the schema and the config reference in the same commit");
    }

    /** A check on the check: the scan must actually find the keys, or an empty list passes for free. */
    @Test
    void theScanFindsTheDocumentedKeys() throws Exception {
        assertTrue(documentedKeys().size() > 50,
                "found " + documentedKeys().size() + " vellum.* keys in VellumConfigKeys, which is too few to "
                        + "be the real surface -- the reflection has gone blind and the assertion above is "
                        + "vacuous. It read 76 when this was written");
    }

    private static List<String> documentedKeys() throws Exception {
        List<String> keys = new ArrayList<>();
        for (Field f : VellumConfigKeys.class.getDeclaredFields()) {
            if (f.getType() == String.class && Modifier.isStatic(f.getModifiers())
                    && f.get(null) instanceof String value && value.startsWith("vellum.")) {
                keys.add(value);
            }
        }
        return keys;
    }

    private static ServerLauncher.Config config(Map<String, String> extra) {
        Map<String, String> map = new LinkedHashMap<>(Map.of(
                "vellum.repository.port", "0",
                "vellum.admin.port", "0"));
        map.putAll(extra);
        return ServerLauncher.Config.from(
                com.humanfactor.emf.repository.config.Config.of(ConfigSource.map(map)));
    }
}
