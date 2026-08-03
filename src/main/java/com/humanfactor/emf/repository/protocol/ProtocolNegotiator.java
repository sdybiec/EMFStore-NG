package com.humanfactor.emf.repository.protocol;

/**
 * Negotiates the protocol version at session start (spec §14.3). The server supports a
 * documented range {@code [minSupported, current]} within one major version; a client
 * outside the range gets a clear error rather than a crash.
 */
public final class ProtocolNegotiator {

    private final FormatVersion current;
    private final FormatVersion minSupported;

    public ProtocolNegotiator(FormatVersion current, FormatVersion minSupported) {
        this.current = current;
        this.minSupported = minSupported;
    }

    /** Returns the agreed version, or throws {@link IncompatibleProtocolException}. */
    public FormatVersion negotiate(FormatVersion client) {
        if (client.major() != current.major()) {
            throw new IncompatibleProtocolException(
                    "protocol major mismatch: client " + client + " vs server " + current);
        }
        if (client.compareTo(minSupported) < 0) {
            throw new IncompatibleProtocolException(
                    "client protocol " + client + " too old (min " + minSupported + ") — upgrade client");
        }
        if (client.compareTo(current) > 0) {
            throw new IncompatibleProtocolException(
                    "client protocol " + client + " newer than server " + current + " — upgrade server");
        }
        // agree on the lower of the two (server can speak down to the client's minor)
        return client;
    }
}
