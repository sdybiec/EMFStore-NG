package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.files.BlobService;
import com.humanfactor.emf.repository.clientkit.files.BlobTransport;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The behavioural contract every {@link BlobTransport} must satisfy (ADR 0004 conformance TCK). Extend it and
 * return the implementation under test from {@link #transport()} — the in-memory fake, the production
 * {@code HttpBlobTransport}, or any future binding — and the same cases pin them all to identical behaviour:
 * content-addressing, dedup, byte-exact round-trip, and — the case that catches a real divergence — an <em>absent
 * blob returns {@code null}</em> rather than throwing.
 */
public abstract class BlobTransportContract {

    /** The implementation under test. JUnit builds a fresh test instance per method, so this may hold fresh state. */
    protected abstract BlobTransport transport();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void putReturnsTheContentAddressAndGetRoundTripsTheBytes() {
        BlobTransport transport = transport();
        byte[] data = bytes("hello, blob");
        String hash = transport.putBlob(data);
        assertEquals(BlobService.sha256(data), hash, "putBlob returns the content-addressed hash");
        assertArrayEquals(data, transport.getBlob(hash), "getBlob returns the exact bytes");
    }

    @Test
    void identicalContentDeduplicatesToTheSameHash() {
        BlobTransport transport = transport();
        String first = transport.putBlob(bytes("same bytes"));
        String second = transport.putBlob(bytes("same bytes"));
        assertEquals(first, second, "content-addressing: identical bytes → identical hash");
    }

    @Test
    void differentContentGetsDifferentHashes() {
        BlobTransport transport = transport();
        assertNotEquals(transport.putBlob(bytes("alpha")), transport.putBlob(bytes("beta")));
    }

    @Test
    void getBlobReturnsNullForAnAbsentHash() {
        // The seam's contract for "no such blob" is null — not an exception. (The HTTP binding maps the server's
        // 404 to null; a binding that leaks the transport error would fail here.)
        assertNull(transport().getBlob("0000000000000000000000000000000000000000000000000000000000000000"));
    }

    @Test
    void emptyContentIsAValidBlob() {
        BlobTransport transport = transport();
        String hash = transport.putBlob(new byte[0]);
        assertEquals(BlobService.sha256(new byte[0]), hash);
        assertArrayEquals(new byte[0], transport.getBlob(hash));
    }
}
