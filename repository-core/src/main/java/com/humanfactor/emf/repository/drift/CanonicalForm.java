package com.humanfactor.emf.repository.drift;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * <b>The one canonicalisation rule</b>, shared by everything in this package that hashes model content.
 *
 * <p>Extracted rather than copied, and that is the whole reason this class exists. {@link ProjectDigest} owned
 * these rules privately; {@link HistoryChain} needs the same treatment for an operation's encoding. A second
 * implementation would be a second definition of "what are these bytes?", and two definitions of that question
 * drifting apart is the exact defect this package exists to detect — so the alternative was to reproduce the
 * failure inside its own detectors.
 *
 * <p>The rules, and the asymmetry between them, are documented on {@link ProjectDigest}; only the third is
 * counter-intuitive enough to restate here:
 *
 * <ul>
 *   <li><b>Object keys are sorted, recursively.</b> Key order is not part of a value.</li>
 *   <li><b>Arrays are left exactly as they are.</b> Sorting them would be one word shorter and would make every
 *       hash built on this blind to an ordering divergence — which is, for a history chain, the entire point.</li>
 * </ul>
 *
 * <p><b>This is a permanent compatibility surface.</b> Changing what it emits invalidates every stored digest and
 * every stored chain at once. It is pinned from two directions: {@code ProjectDigest}'s golden test spells out a
 * whole canonical form, and the merge-parity gate proves the transpiled engine emits the identical bytes.
 */
final class CanonicalForm {

    private CanonicalForm() {
    }

    /** Object keys sorted recursively; arrays untouched. */
    static Object canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> sorted = new TreeMap<>();
            for (Map.Entry<?, ?> e : map.entrySet()) {
                sorted.put(String.valueOf(e.getKey()), canonical(e.getValue()));
            }
            return new LinkedHashMap<>(sorted); // a plain map for Json.write, already in canonical order
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            for (Object item : list) {
                out.add(canonical(item));
            }
            return out;
        }
        return value;
    }
}
