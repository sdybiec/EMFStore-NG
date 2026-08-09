package com.humanfactor.emf.repository.logging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The runtime root-log-level knob: validates + remembers the level (the backend push is best-effort). */
class LogLevelControllerTest {

    @Test
    void startsAtTheInitialLevelAndRoundTripsCaseInsensitively() {
        LogLevelController c = new LogLevelController("DEBUG");
        assertEquals("DEBUG", c.level());

        c.setLevel("warn"); // case-insensitive
        assertEquals("WARN", c.level());
    }

    @Test
    void acceptsEveryStandardLevel() {
        for (String level : LogLevelController.LEVELS) {
            assertEquals(level, new LogLevelController(level).level());
        }
    }

    @Test
    void rejectsAnUnknownLevelAndLeavesTheCurrentOneUntouched() {
        assertThrows(IllegalArgumentException.class, () -> new LogLevelController("nope"));

        LogLevelController c = new LogLevelController("INFO");
        assertThrows(IllegalArgumentException.class, () -> c.setLevel("LOUD"));
        assertEquals("INFO", c.level(), "a rejected set does not change the level");
    }
}
