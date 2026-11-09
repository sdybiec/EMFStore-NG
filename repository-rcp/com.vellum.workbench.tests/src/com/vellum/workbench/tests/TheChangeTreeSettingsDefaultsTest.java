package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.vellum.rcp.ui.changetree.ChangeTreeSettings;
import org.junit.Test;

/**
 * {@link ChangeTreeSettings#defaults()} — what a host that supplies no settings gets.
 *
 * <h2>Why this had no test, which is the interesting part</h2>
 * ADR 0020 tier 2 moved the change tree into the reusable kit behind this seam, and bound <em>every</em>
 * workbench construction site to the workbench's own preferences — deliberately, so that behaviour would not
 * change. The consequence is that {@code defaults()} became **dead code in this repository**: it exists for a
 * host that supplies nothing, and there is no such host here. The audit ledger recorded that as the price of
 * the move, and this is it being paid rather than noted again.
 *
 * <p>So these are not tests of a behaviour anybody here depends on. They are the only execution these methods
 * get before an adopter's first run, which is exactly the argument for having them.
 *
 * <h2>Why the values are asserted literally</h2>
 * A test that reads {@code defaults().autoExpandLimit()} and asserts it equals
 * {@code defaults().autoExpandLimit()} would pass under any value, which is the vacuity
 * {@code NoTestAssertsATautologyTest} exists to refuse in its crudest form. The numbers below are written out,
 * so changing a default is a deliberate edit to a test that says what it was.
 */
public final class TheChangeTreeSettingsDefaultsTest {

    @Test
    public void aHostThatSuppliesNothingGetsNamesAndNoIcons() {
        ChangeTreeSettings defaults = ChangeTreeSettings.defaults();

        assertEquals("names, not ids — the id is for somebody debugging, the name is for everybody else",
                ChangeTreeSettings.NAME_DISPLAY_NAME, defaults.nameDisplay());
        assertFalse("type icons need a metamodel-aware provider the host may not have installed",
                defaults.showTypeIcons());
        assertEquals("expand a small tree, leave a large one collapsed", 20, defaults.autoExpandLimit());
    }

    /**
     * The remembered filter is empty and stays empty: {@code rememberFilter} is a no-op.
     *
     * <p>Not an oversight and not laziness — a host that supplied no settings has nowhere to remember it.
     * Keeping the string in the object instead would remember it for the lifetime of one tree and lose it on
     * reopen, which is neither of the two behaviours anybody wants, and would make the default stateful in a way
     * two trees would then disagree about.
     */
    @Test
    public void theDefaultRemembersNoFilterBecauseItHasNowhereToPutOne() {
        ChangeTreeSettings defaults = ChangeTreeSettings.defaults();
        assertEquals("", defaults.lastFilter());

        defaults.rememberFilter("attribute");

        assertEquals("a no-op, not a setter: the default has no store behind it",
                "", defaults.lastFilter());
    }

    /**
     * Each call hands back a fresh instance, and nothing here is shared.
     *
     * <p>Worth pinning because the obvious "improvement" is a single static instance, and these objects are
     * handed to widgets that outlive a dialog. A shared default would be harmless only for as long as every
     * method on it stayed stateless — and {@code rememberFilter} is the method somebody will eventually make
     * remember something.
     */
    @Test
    public void everyCallIsItsOwnInstanceWithTheSameAnswers() {
        ChangeTreeSettings first = ChangeTreeSettings.defaults();
        ChangeTreeSettings second = ChangeTreeSettings.defaults();

        assertFalse("not a shared singleton", first == second);
        assertEquals(first.nameDisplay(), second.nameDisplay());
        assertEquals(first.autoExpandLimit(), second.autoExpandLimit());
    }

    /**
     * The three name-display constants are distinct, which is the whole reason they are constants.
     *
     * <p>{@code ChangeTreeLabelProvider} switches on them, and the workbench's preference values are compared
     * against them directly because the two sets have always been the same three strings. Two constants sharing
     * a value would make one branch of that switch unreachable and nothing else would complain.
     */
    @Test
    public void theNameDisplayConstantsAreThreeDifferentValues() {
        assertTrue(ChangeTreeSettings.NAME_DISPLAY_NAME.length() > 0);
        assertFalse(ChangeTreeSettings.NAME_DISPLAY_NAME.equals(ChangeTreeSettings.NAME_DISPLAY_ID));
        assertFalse(ChangeTreeSettings.NAME_DISPLAY_ID.equals(ChangeTreeSettings.NAME_DISPLAY_BOTH));
        assertFalse(ChangeTreeSettings.NAME_DISPLAY_BOTH.equals(ChangeTreeSettings.NAME_DISPLAY_NAME));
        assertSame("the default must be one of the three, not a fourth spelling",
                ChangeTreeSettings.NAME_DISPLAY_NAME, ChangeTreeSettings.defaults().nameDisplay());
    }
}
