package com.humanfactor.emf.repository.clientkit.diag;

/**
 * Wall-clock milliseconds, injected so the {@link DiagnosticsRecorder} is deterministic under test. The default
 * delegates to {@link System#currentTimeMillis()}.
 */
@FunctionalInterface
public interface TimeSource {

    long nowMillis();

    static TimeSource systemClock() {
        return System::currentTimeMillis;
    }
}
