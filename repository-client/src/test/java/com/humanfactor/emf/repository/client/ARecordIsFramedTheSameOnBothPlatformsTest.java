package com.humanfactor.emf.repository.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/**
 * The desktop's record framing, pinned to bytes — the same bytes {@code vellum-client-web/test/pending.test.ts} pins
 * for the browser's {@code encodeRecord}.
 *
 * <p>The two logs are meant to be byte-compatible, and nothing compared them: each side had its own test of its own
 * reader against its own writer, which a change made to both, or to one, passes either way. Two tests asserting one
 * constant are what make "the same format" a checked claim. Change the format on one side and its test fails; change
 * it on both and both constants have to move, in plain sight.
 */
class ARecordIsFramedTheSameOnBothPlatformsTest {

    /** {@code [-3][5][crc32 of 00000005 68656c6c6f]["hello"]} — the same string is in the TypeScript test. */
    static final String HELLO = "fffffffd" + "00000005" + "46f6d486" + "68656c6c6f";

    @Test
    void helloIsFramedAsTheBrowserFramesIt() {
        ByteBuffer framed = DurablePendingLog.frame("hello".getBytes(StandardCharsets.UTF_8));
        byte[] bytes = new byte[framed.remaining()];
        framed.get(bytes);
        assertEquals(HELLO, HexFormat.of().formatHex(bytes));
    }
}
