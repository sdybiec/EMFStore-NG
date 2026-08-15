package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.merge.FeatureJoins;
import com.humanfactor.emf.repository.merge.JoinSemilattice;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** The UI-facing {@link RegisterJoin} vocabulary: lawful semilattices, and the {@link FeatureJoins} it builds. */
class RegisterJoinTest {

    @Test
    void eachKindComputesTheExpectedJoin() {
        assertEquals(9, RegisterJoin.MAX.semilattice().join(5, 9));
        assertEquals(5, RegisterJoin.MIN.semilattice().join(5, 9));
        assertEquals(true, RegisterJoin.OR.semilattice().join(false, true));
        assertEquals(false, RegisterJoin.AND.semilattice().join(true, false));
        assertEquals("b", RegisterJoin.MAX.semilattice().join("a", "b")); // any Comparable, not just numbers
    }

    @Test
    void everyKindObeysTheSemilatticeLaws() {
        Object[] ints = {-2, 0, 3};
        for (RegisterJoin kind : new RegisterJoin[] {RegisterJoin.MAX, RegisterJoin.MIN}) {
            JoinSemilattice<Object> j = kind.semilattice();
            for (Object a : ints) {
                for (Object b : ints) {
                    assertEquals(j.join(a, b), j.join(b, a), kind + " commutative");
                    assertTrue(j.selectsaSide(a, b), kind + " selects a side");
                    for (Object c : ints) {
                        assertEquals(j.join(a, j.join(b, c)), j.join(j.join(a, b), c), kind + " associative");
                    }
                }
                assertEquals(a, j.join(a, a), kind + " idempotent");
            }
        }
    }

    @Test
    void buildsaFeatureJoinsFromDeclarations() {
        FeatureJoins joins = RegisterJoin.toFeatureJoins(Map.of("rank", RegisterJoin.MAX, "done", RegisterJoin.OR));
        assertEquals(9, joins.joinFor("rank").orElseThrow().join(5, 9));
        assertEquals(true, joins.joinFor("done").orElseThrow().join(false, true));
        assertTrue(joins.joinFor("unlisted").isEmpty()); // undeclared feature keeps normal conflict handling
    }

    @Test
    void parseIsTolerantOfUnknownAndNullNames() {
        assertEquals(RegisterJoin.MAX, RegisterJoin.parse("MAX"));
        assertNull(RegisterJoin.parse("WOBBLE"));
        assertNull(RegisterJoin.parse(null));
    }
}
