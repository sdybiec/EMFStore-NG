package com.humanfactor.emf.repository.drift;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The hash that lets the browser compute a state digest, held to two independent standards.
 *
 * <h2>Why two, and why neither alone would do</h2>
 * Hand-writing a cryptographic primitive is only defensible if its correctness is <b>decidable</b> rather than
 * asserted, and these two checks fail in different ways:
 *
 * <ul>
 *   <li><b>The published vectors</b> (FIPS 180-4) answer <i>is this really SHA-256?</i> They come from outside
 *       this repository, so no amount of internal consistency can satisfy them. A typo in one of the 64 round
 *       constants fails here.</li>
 *   <li><b>The differential against {@link MessageDigest}</b> answers <i>does it agree with the JDK on inputs
 *       nobody thought to write down?</i> Thousands of random lengths, concentrated where SHA-256's padding
 *       decides things: the block boundary and the point where the length field forces an extra block.</li>
 * </ul>
 *
 * The vectors alone would pass an implementation correct for four inputs. The differential alone would pass two
 * implementations that are wrong in the same way — which is not hypothetical here, since a differential is
 * exactly what {@code docs/design/the-browser-digest.md} §5 rejected as the design for this hash.
 */
class Sha256Test {

    /**
     * The three examples in FIPS 180-4, quoted by their published digests.
     *
     * <p>These are the assertion that makes this implementation checkable by someone who does not trust this
     * repository: the values can be looked up, and they are not derived from anything here.
     */
    @Test
    void thePublishedVectorsHold() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                Sha256.ofUtf8(""),
                "the empty-string vector");
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                Sha256.ofUtf8("abc"),
                "FIPS 180-4 example 1 (one block)");
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
                Sha256.ofUtf8("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"),
                "FIPS 180-4 example 2 (two blocks)");
    }

    /** The long vector, which is the one that exercises the multi-block loop rather than its first iteration. */
    @Test
    void theMillionCharacterVectorHolds() {
        StringBuilder sb = new StringBuilder(1_000_000);
        for (int i = 0; i < 1_000_000; i++) {
            sb.append('a');
        }
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
                Sha256.ofUtf8(sb.toString()),
                "FIPS 180-4 example 3 (one million 'a')");
    }

    /**
     * Agreement with the JDK at every length from 0 to 200, which covers every padding case there is.
     *
     * <p>The interesting lengths are 55/56 (where the eight-byte length field no longer fits beside the message
     * in one block) and 63/64/65 (the block boundary). Sweeping the whole range rather than naming those four
     * means a future change to the padding arithmetic cannot land in a gap between chosen cases.
     */
    @Test
    void everyPaddingBoundaryAgreesWithTheJdk() throws NoSuchAlgorithmException {
        MessageDigest jdk = MessageDigest.getInstance("SHA-256");
        Random random = new Random(20250911L);
        for (int length = 0; length <= 200; length++) {
            byte[] message = new byte[length];
            random.nextBytes(message);
            assertArrayEquals(jdk.digest(message), Sha256.of(message),
                    "disagreed with MessageDigest at length " + length);
        }
    }

    /** And at sizes past the point where anyone would still be checking by hand. */
    @Test
    void largeRandomInputsAgreeWithTheJdk() throws NoSuchAlgorithmException {
        MessageDigest jdk = MessageDigest.getInstance("SHA-256");
        Random random = new Random(8675309L);
        for (int i = 0; i < 200; i++) {
            byte[] message = new byte[random.nextInt(50_000)];
            random.nextBytes(message);
            assertArrayEquals(jdk.digest(message), Sha256.of(message),
                    "disagreed with MessageDigest on a random " + message.length + "-byte input");
        }
    }

    /**
     * The UTF-8 encoder, cross-examined against {@code String.getBytes(UTF_8)}.
     *
     * <p>It exists so the digest does not depend on a JRE emulation in the browser — which means it is a second
     * implementation of something the JDK already does, and the thing to prove about a second implementation is
     * that it agrees with the first. The named cases are the encoder's branches; the random sweep is for the
     * ones nobody named.
     */
    @Test
    void theUtf8EncoderMatchesTheJdk() {
        // Written as explicit code points rather than as characters in the source. Three of these are
        // invisible when pasted literally — NUL, DEL and U+0080 — and an editor that shows nothing where a test
        // case should be is a test case nobody can review. The boundaries are the UTF-8 width changes: the last
        // 1-byte value, the first and last 2-byte, the first 3-byte, and the last BMP value.
        String[] named = {
            "", "a", "abc",
            cp(0x00),                          // NUL: an ordinary 1-byte character to UTF-8
            cp(0x7f),                          // last 1-byte
            cp(0x80), cp(0x07ff),              // first and last 2-byte
            cp(0x0800), cp(0xffff),            // first 3-byte, last BMP
            cp(0xe9),                          // e-acute
            cp(0x4e2d) + cp(0x6587),           // CJK
            "\ud83d\ude00",                    // 4-byte, a surrogate pair
            "a" + cp(0xe9) + cp(0x4e2d) + "\ud83d\ude00z",   // all four widths in one string
        };
        for (String text : named) {
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Sha256.utf8(text),
                    "UTF-8 encoding differs for " + describe(text));
        }

        Random random = new Random(4242L);
        for (int i = 0; i < 2_000; i++) {
            StringBuilder sb = new StringBuilder();
            for (int n = random.nextInt(40); n > 0; n--) {
                sb.append((char) random.nextInt(0x10000));
            }
            String text = sb.toString();
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Sha256.utf8(text),
                    "UTF-8 encoding differs for " + describe(text));
        }
    }

    /**
     * <b>The unpaired surrogate, which is the one case where "match the JDK" is a real decision.</b>
     *
     * <p>A lone surrogate has no UTF-8 encoding at all. The JDK's encoder does not fail; it substitutes
     * {@code '?'}. This implementation does the same, and that is a choice rather than an inevitability — so it
     * is pinned here rather than left to whatever the code happens to do. The alternative, throwing, would make a
     * digest impossible to take on a model a {@code char} attribute can legally hold.
     */
    @Test
    void anUnpairedSurrogateBecomesAQuestionMarkOnBothSides() {
        for (String text : new String[] {"\ud83d", "\ude00", "a\ud83db", "\ud83d\ud83d", "\ude00\ud83d"}) {
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Sha256.utf8(text),
                    "unpaired surrogate handled differently from the JDK: " + describe(text));
        }
        assertArrayEquals(new byte[] {'?'}, Sha256.utf8("\ud83d"));
    }

    /**
     * The character writer agrees with the array encoder, for every shape either has to handle.
     *
     * <p>{@link Sha256.Utf8Writer} exists so a caller writing a document a token at a time need not build the
     * string first. It is therefore a <b>second entry point to UTF-8</b>, and the class javadoc's whole argument
     * for hand-writing this is that UTF-8 has one owner — so the two have to be held against each other rather
     * than both believed. {@link Sha256#utf8(String)} is the pinned one, tested against the JDK above; this
     * pins the writer against {@link Sha256#ofUtf8}, which is built on it.
     *
     * <p>The corpus is chosen for the boundaries that matter to the writer and not to the array: the one, two,
     * three and four-byte encodings, both halves of a surrogate pair, a lone half of each kind, and lengths
     * that straddle the 64-byte compression block and the 256-byte staging buffer. An encoder that is right in
     * the middle and wrong at a boundary is the normal way this goes wrong.
     */
    @Test
    void theCharacterWriterAgreesWithTheArrayEncoder() {
        for (String text : corpus()) {
            assertEquals(Sha256.ofUtf8(text), Sha256.streaming().utf8Writer().put(text).hex(),
                    "the writer and the array encoder disagree on " + describe(text));
        }
    }

    /**
     * The same, writing one character at a time — which is how {@code Json}'s writer actually drives it.
     *
     * <p>A separate test from the one above because {@code put(String)} and a loop of {@code put(char)} take
     * different paths through the pending-surrogate state: writing a pair as one string never has to hold the
     * high half across a call, and writing it as two chars always does. The second is the real production
     * shape, since the sink receives a key, a colon and a value separately.
     */
    @Test
    void theWriterIsIndifferentToWhereTheCallsFall() {
        for (String text : corpus()) {
            Sha256.Utf8Writer writer = Sha256.streaming().utf8Writer();
            for (int i = 0; i < text.length(); i++) {
                writer.put(text.charAt(i));
            }
            assertEquals(Sha256.ofUtf8(text), writer.hex(),
                    "a pair or a boundary was mishandled when the calls were split per character: "
                            + describe(text));
        }
    }

    /**
     * A high surrogate left at the end of a document is still written.
     *
     * <p>The one case where the writer could lose a byte rather than get one wrong: a high surrogate is held
     * back because the next character decides what it means, and if nothing comes it is unpaired and the JDK
     * writes {@code '?'}. {@link Sha256.Utf8Writer#hex()} is where that gets settled, which is why the writer
     * offers {@code hex()} at all instead of letting callers take the digest off the {@code Streaming} —
     * doing that would silently omit the last byte of such a document.
     */
    @Test
    void aHighSurrogateLeftDanglingIsWrittenWhenTheDigestIsTaken() {
        assertEquals(Sha256.ofUtf8("a\ud83d"), Sha256.streaming().utf8Writer().put("a\ud83d").hex(),
                "a document ending on a high surrogate lost its last byte");
        assertEquals(Sha256.ofUtf8("\ud83d"), Sha256.streaming().utf8Writer().put('\ud83d').hex(),
                "a document that is nothing but a high surrogate hashed as empty");
    }

    /** The shapes both encoders have to agree on. See {@link #theCharacterWriterAgreesWithTheArrayEncoder}. */
    private static List<String> corpus() {
        List<String> corpus = new ArrayList<>(List.of(
                "",
                "a",
                "{\"elements\":[]}",
                cp(0x7f),                                   // one byte, top of the range
                cp(0x80),                                   // two bytes, bottom
                cp(0x7ff),                                  // two bytes, top
                cp(0x800),                                  // three bytes, bottom
                cp(0xffff - 0x800),                         // three bytes, mid
                "\ud83d\ude00",                              // four bytes: a surrogate pair
                "a\ud83d\ude00b",
                "\ud83d",                                    // unpaired high
                "\ude00",                                    // unpaired low
                "\ud83d\ud83d",                              // high then high
                "\ude00\ud83d",                              // low then high
                "\ud83d\ude00\ud83d"));                      // a pair then a dangling high

        // Lengths that straddle the 64-byte block and the 256-byte staging buffer, in one, two and four-byte
        // characters, so a boundary cannot be crossed in only one encoding width.
        for (int n : new int[] {1, 63, 64, 65, 127, 128, 129, 255, 256, 257, 511, 512, 513}) {
            corpus.add("x".repeat(n));
            corpus.add(cp(0x80).repeat(n));
            corpus.add("\ud83d\ude00".repeat(n));
        }
        return corpus;
    }

    /**
     * What giving up {@code MessageDigest}'s intrinsic actually costs, measured rather than argued about.
     *
     * <p>The design note refused to adopt this hash until somebody benchmarked it, which is the same discipline
     * the drift note applied to its own option A. The assertion is deliberately loose — this is a guard against a
     * <em>collapse</em> in throughput, not a benchmark, and a tight bound on a shared CI machine would be a flaky
     * test that teaches people to ignore it. The number that mattered for the decision is printed, and the
     * decision itself is recorded in the note.
     *
     * <p>What makes the cost affordable is not the ratio but <b>where the digest is taken</b>: at snapshots,
     * which the snapshot policy has already decided to materialise, and never on the per-commit path.
     */
    @Test
    void theCostOfGivingUpTheIntrinsicIsBounded() throws NoSuchAlgorithmException {
        byte[] payload = new byte[256 * 1024];          // a large project's canonical form, roughly
        new Random(1L).nextBytes(payload);
        MessageDigest jdk = MessageDigest.getInstance("SHA-256");

        for (int i = 0; i < 20; i++) {                   // let both reach steady state before timing either
            jdk.digest(payload);
            Sha256.of(payload);
        }
        long jdkNanos = time(() -> jdk.digest(payload));
        long oursNanos = time(() -> Sha256.of(payload));

        double ratio = (double) oursNanos / jdkNanos;
        System.out.printf("SHA-256 over %d KiB: MessageDigest %.2f ms, Sha256 %.2f ms (%.1fx)%n",
                payload.length / 1024, jdkNanos / 1e6, oursNanos / 1e6, ratio);
        assertTrue(ratio < 25.0,
                "the pure-Java hash is " + String.format("%.1f", ratio) + "x the JDK's, which is past the point "
                        + "where 'it only runs at snapshots' carries the argument — re-measure and re-decide");
    }

    private static long time(Runnable work) {
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) {
            work.run();
        }
        return (System.nanoTime() - start) / 20;
    }

    /** One character as a string, by code point — see the comment on {@code named}. */
    private static String cp(int codePoint) {
        return String.valueOf((char) codePoint);
    }

    private static String describe(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            sb.append(c >= 0x20 && c < 0x7f ? String.valueOf(c) : String.format("\\u%04x", (int) c));
        }
        return sb.append('"').toString();
    }
}
