package com.vellum.workbench.tests;

import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.logging.PlatformLog;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.eclipse.core.runtime.Platform;
import org.junit.Test;

/**
 * A line written through {@link PlatformLog} at INFO or WARN reaches the platform log file, which is what the Error
 * Log view shows, and names the class that wrote it.
 *
 * <p>Neither did. {@code PlatformLog} named each OSGi logger after its class, and Equinox's log writer takes entries of
 * every level only from its own logger, {@code org.eclipse.equinox.logger}, and only errors from any other name: it
 * checks the name before the level ({@code EquinoxLogWriter.isLoggable}). So every {@code info} and {@code warn} in the
 * workbench was dropped from the Error Log — the editor choice {@code ModelEditorOpener} reports, the metamodels
 * {@code MetamodelStartup} registers, the Local Vellum reaper's adoptions, and every warning behind the SDK's
 * {@code Logger} seam. Found when the editor-choice report, whose point is to be read there, was missing from a test
 * runtime's {@code .log} that the suite had opened the sample in many times; that log held only errors. Both tests
 * here failed before the fix.
 *
 * <p>Read from the file rather than from a log listener, because a listener sees what the log service accepted, and
 * the question is what a user can read.
 */
public class WhatPlatformLogWritesReachesTheLogFileTest {

    private static final String TAG = "[" + WhatPlatformLogWritesReachesTheLogFileTest.class.getName() + "] ";

    @Test
    public void anInfoLineIsWrittenToTheLogFileUnderItsClass() throws Exception {
        String token = "info line " + UUID.randomUUID();
        PlatformLog.forClass(WhatPlatformLogWritesReachesTheLogFileTest.class).info(token);

        assertTrue("an INFO line logged through PlatformLog never reached " + logFile(), reaches(TAG + token));
    }

    @Test
    public void aWarningIsWrittenToTheLogFileUnderItsClass() throws Exception {
        String token = "warning line " + UUID.randomUUID();
        PlatformLog.forClass(WhatPlatformLogWritesReachesTheLogFileTest.class).warn(token);

        assertTrue("a WARN line logged through PlatformLog never reached " + logFile(), reaches(TAG + token));
    }

    private static boolean reaches(String text) throws Exception {
        Path log = logFile();
        long deadline = System.nanoTime() + 10_000_000_000L; // the log is written off the caller's thread
        while (System.nanoTime() < deadline) {
            if (Files.exists(log) && Files.readString(log, StandardCharsets.UTF_8).contains(text)) {
                return true;
            }
            Thread.sleep(50);
        }
        return false;
    }

    private static Path logFile() {
        return Path.of(Platform.getLogFileLocation().toOSString());
    }
}
