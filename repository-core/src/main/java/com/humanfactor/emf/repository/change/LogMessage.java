package com.humanfactor.emf.repository.change;

import java.io.Serializable;
import java.time.Instant;

/**
 * Accounting information attached to a {@link ChangePackage} (spec §4.3): the
 * modifying user, a timestamp, and a human-readable log message.
 */
public record LogMessage(String author, Instant timestamp, String message) implements Serializable {
    private static final long serialVersionUID = 1L;
}
