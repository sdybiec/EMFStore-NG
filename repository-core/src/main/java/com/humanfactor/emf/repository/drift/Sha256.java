package com.humanfactor.emf.repository.drift;

/**
 * <b>SHA-256, written once and run by both runtimes.</b>
 *
 * <h2>Why this exists when the JDK already has one</h2>
 * {@link java.security.MessageDigest} is the obvious answer on the server and does not exist in the browser: J2CL
 * does not emulate {@code java.security}, and {@code BrowserSourceClosureTest} refuses any source that imports it.
 * So a state digest — whose entire purpose is to be <em>compared across that boundary</em> — could be computed on
 * one side only, and {@link ProjectDigest} had to be kept out of the browser closure because of it.
 *
 * <p>The alternative considered and rejected was {@code crypto.subtle.digest}, which the browser has natively and
 * which is asynchronous. That would have left a synchronous digest API on the JVM and an asynchronous one in the
 * browser — <b>two shapes for the one definition that exists to be single</b>, which is the failure the drift
 * feature was built to detect, reproduced inside its own solution. See
 * {@code docs/design/the-browser-digest.md} §4.
 *
 * <p>So: one implementation, transpiled, called by both. Identity is by construction rather than by agreement,
 * and there is no second implementation left to drift.
 *
 * <h2>Why it is safe to hand-write this particular thing</h2>
 * Hand-writing a cryptographic primitive is normally a bad trade. It is a good one here for a reason specific to
 * SHA-256: <b>it has published test vectors, so "is this really SHA-256?" is decidable rather than trusted.</b>
 * {@code Sha256Test} pins the three FIPS 180-4 examples and the million-{@code a} vector by their published
 * digests, and separately cross-examines this implementation against {@code MessageDigest} over thousands of
 * random inputs at every length around the block and padding boundaries. A typo in one of the 64 round constants
 * cannot survive either check.
 *
 * <h2>Portability rules this code obeys, and why each one is here</h2>
 * <ul>
 *   <li><b>32-bit {@code int} arithmetic only.</b> SHA-256 is defined over 32-bit words, and J2CL compiles a Java
 *       {@code int} to a JavaScript number with the same wrapping semantics. A {@code long} would be emulated as
 *       a pair of ints — correct, but slower and unnecessary. The 64-bit length field is written as two ints
 *       rather than one long for exactly that reason.</li>
 *   <li><b>Its own UTF-8 encoder.</b> {@link #ofUtf8} does not call {@code String.getBytes(UTF_8)}, because that
 *       is a JRE emulation in the browser and this whole line of work exists because an unverified emulation on a
 *       value that crosses the boundary is where the defects were. The encoder below is a dozen lines of char
 *       arithmetic, and {@code Sha256Test} pins it against {@code getBytes} differentially — including the
 *       unpaired surrogate, which the JDK replaces with {@code '?'} and so does this.</li>
 *   <li><b>No {@code Character.forDigit}, no {@code String.format}.</b> Hex comes from a literal table. The point
 *       is to depend on as little emulated library surface as possible, since every dependency is a thing that
 *       could differ and nothing would say so.</li>
 * </ul>
 *
 * <h2>Cost</h2>
 * The JVM gives up {@code MessageDigest}'s intrinsic. That was measured rather than argued about before this
 * landed — see {@code Sha256Test.theCostOfGivingUpTheIntrinsicIsBounded} and the design note — and it is
 * affordable because of <em>where</em> the digest is taken: at snapshots, which the snapshot policy has already
 * decided to materialise, and never on the per-commit path every node serialises on.
 *
 * <p><b>That sentence is still true and no longer settles the question.</b> Measured on the real workload
 * rather than on the 256 KiB buffer the test uses — {@code WhereACommitsAllocationGoesTest}, 2026-10-03, a
 * 4,601-element project fed element by element — this hash runs at <b>64–68 MB/s against the JDK's
 * 190–250 MB/s</b>, a ratio of 3.0–3.6× that sits comfortably inside the test's bound of 25. What moved is not
 * the ratio but the weight of the thing it multiplies: hashing is <b>about 45 % of the elapsed time of
 * {@code ProjectDigest.of}</b>, and that method is 65 % of a snapshot commit's allocation on a library that
 * grows with every import. "At snapshots" was offered as a place where cost does not matter; on a
 * half-million-element project the snapshot commits are the pauses a user reports.
 *
 * <p>Note what the two measurements are measuring. {@code Sha256Test} hashes one 256 KiB array in a single
 * call; this workload makes ~4,600 calls of ~270 bytes each, so per-call overhead is in it and the ratios are
 * not the same number measured twice.
 *
 * <p>So the portability argument above is undisturbed — there is still one implementation and still nothing to
 * drift — and the <em>performance</em> argument now has a load-bearing consequence it did not have when it was
 * written. If this becomes the thing to fix, the fix that keeps the design is a block-oriented
 * {@code Streaming.update(byte[], int, int)}: it copies one byte at a time into its 64-byte block with a
 * bounds check and a branch per byte, which is portable but not the only portable shape available.
 */
public final class Sha256 {

    /** Round constants: the first 32 bits of the fractional parts of the cube roots of the first 64 primes. */
    private static final int[] K = {
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
        0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
        0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
        0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
        0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
        0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
        0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
    };

    /** Initial hash value: the first 32 bits of the fractional parts of the square roots of the first 8 primes. */
    private static final int[] H0 = {
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
    };

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private Sha256() {
    }

    /** The lowercase hex SHA-256 of a string's UTF-8 encoding — the form {@link ProjectDigest} stores. */
    public static String ofUtf8(String text) {
        return hex(of(utf8(text)));
    }

    /** The 32 raw digest bytes of {@code message}. */
    public static byte[] of(byte[] message) {
        return new Streaming().update(message).digest();
    }

    /** A digest being built a piece at a time, for input too large to hold as one array. */
    public static Streaming streaming() {
        return new Streaming();
    }

    /**
     * SHA-256 over input supplied in pieces, so the whole message never has to exist at once.
     *
     * <p>Added because {@link ProjectDigest} was holding four full representations of a project to compute one
     * hash — the wire encoding, the canonical copy, the JSON string and its UTF-8 bytes — which measured at about
     * 5 KB of transient heap per model element and ran out of a 2 GB heap part way through importing a
     * forty-thousand-file music library. {@code WireCodec.writeProjectStream} had already solved the same problem
     * for the binary snapshot, one element at a time; the digest path had not adopted it because there was no way
     * to hash anything but a finished array.
     *
     * <p><b>It produces exactly what {@link #of(byte[])} produced</b>, because it <em>is</em> what
     * {@link #of(byte[])} is now implemented in terms of: there is one compression function in this class and both
     * entry points go through it. Two implementations of SHA-256 drifting apart is precisely the defect
     * {@code ProjectDigest} exists to detect, and keeping a second copy here to avoid a refactor would have
     * reproduced it inside the detector.
     *
     * <p>Not thread-safe, and not meant to be: a digest is built by one caller walking one project.
     */
    public static final class Streaming {

        private final int[] h = new int[8];
        private final byte[] block = new byte[64];
        private final int[] schedule = new int[64];
        private int filled;
        private int length;

        private Streaming() {
            System.arraycopy(H0, 0, h, 0, 8);
        }

        /** Adds a string's UTF-8 bytes, encoded the same way {@link #ofUtf8} encodes them. */
        public Streaming updateUtf8(String text) {
            return update(utf8(text));
        }

        /** Adds every byte of {@code bytes}. */
        public Streaming update(byte[] bytes) {
            return update(bytes, 0, bytes.length);
        }

        /** Adds {@code count} bytes from {@code offset}. */
        public Streaming update(byte[] bytes, int offset, int count) {
            for (int i = 0; i < count; i++) {
                block[filled++] = bytes[offset + i];
                if (filled == 64) {
                    compress(block, 0);
                    filled = 0;
                }
            }
            length += count;
            return this;
        }

        /**
         * The 32 raw digest bytes, with the padding appended.
         *
         * <p>Terminal: the padding is folded into the state, so a further {@code update} would continue from a
         * finished message and produce something that is not the SHA-256 of anything. Calling it twice is refused
         * rather than quietly wrong.
         */
        public byte[] digest() {
            if (length < 0) {
                throw new IllegalStateException("this digest has already been taken");
            }
            // The padding, by the same rule byteAt used to materialise positionally: a 0x80 byte, then zeros, then
            // the length in BITS as a 64-bit big-endian integer, filling to the next multiple of 64.
            int messageLength = length;
            block[filled++] = (byte) 0x80;
            if (filled > 56) {
                while (filled < 64) {
                    block[filled++] = 0;
                }
                compress(block, 0);
                filled = 0;
            }
            while (filled < 56) {
                block[filled++] = 0;
            }
            int high = messageLength >>> 29;
            int low = messageLength << 3;
            block[56] = (byte) (high >>> 24);
            block[57] = (byte) (high >>> 16);
            block[58] = (byte) (high >>> 8);
            block[59] = (byte) high;
            block[60] = (byte) (low >>> 24);
            block[61] = (byte) (low >>> 16);
            block[62] = (byte) (low >>> 8);
            block[63] = (byte) low;
            compress(block, 0);
            length = -1;

            byte[] out = new byte[32];
            for (int i = 0; i < 8; i++) {
                out[i * 4] = (byte) (h[i] >>> 24);
                out[i * 4 + 1] = (byte) (h[i] >>> 16);
                out[i * 4 + 2] = (byte) (h[i] >>> 8);
                out[i * 4 + 3] = (byte) h[i];
            }
            return out;
        }

        /** The digest as lowercase hex — the form {@link ProjectDigest} stores. */
        public String hex() {
            return Sha256.hex(digest());
        }

        /** One 64-byte block into the state. The only copy of the round function in this class. */
        private void compress(byte[] from, int at) {
            for (int t = 0; t < 16; t++) {
                int i = at + t * 4;
                schedule[t] = ((from[i] & 0xFF) << 24)
                        | ((from[i + 1] & 0xFF) << 16)
                        | ((from[i + 2] & 0xFF) << 8)
                        | (from[i + 3] & 0xFF);
            }
            for (int t = 16; t < 64; t++) {
                schedule[t] = ssig1(schedule[t - 2]) + schedule[t - 7]
                        + ssig0(schedule[t - 15]) + schedule[t - 16];
            }

            int a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
            for (int t = 0; t < 64; t++) {
                int t1 = hh + bsig1(e) + ((e & f) ^ (~e & g)) + K[t] + schedule[t];
                int t2 = bsig0(a) + ((a & b) ^ (a & c) ^ (b & c));
                hh = g;
                g = f;
                f = e;
                e = d + t1;
                d = c;
                c = b;
                b = a;
                a = t1 + t2;
            }
            h[0] += a;
            h[1] += b;
            h[2] += c;
            h[3] += d;
            h[4] += e;
            h[5] += f;
            h[6] += g;
            h[7] += hh;
        }
    }

    private static int bsig0(int x) {
        return rotr(x, 2) ^ rotr(x, 13) ^ rotr(x, 22);
    }

    private static int bsig1(int x) {
        return rotr(x, 6) ^ rotr(x, 11) ^ rotr(x, 25);
    }

    private static int ssig0(int x) {
        return rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3);
    }

    private static int ssig1(int x) {
        return rotr(x, 17) ^ rotr(x, 19) ^ (x >>> 10);
    }

    private static int rotr(int x, int n) {
        return (x >>> n) | (x << (32 - n));
    }

    /**
     * UTF-8, encoded here rather than by {@code String.getBytes(UTF_8)}.
     *
     * <p>Matches the JDK byte for byte, including its treatment of an unpaired surrogate — which has no UTF-8
     * encoding, and which the JDK's encoder replaces with {@code '?'}. Pinned differentially rather than assumed.
     */
    static byte[] utf8(String text) {
        int length = text.length();
        int size = 0;
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                size += 1;
            } else if (c < 0x800) {
                size += 2;
            } else if (isHighSurrogate(c) && i + 1 < length && isLowSurrogate(text.charAt(i + 1))) {
                size += 4;
                i++;
            } else if (isHighSurrogate(c) || isLowSurrogate(c)) {
                size += 1;                          // unpaired: the JDK writes '?'
            } else {
                size += 3;
            }
        }

        byte[] out = new byte[size];
        int p = 0;
        for (int i = 0; i < length; i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                out[p++] = (byte) c;
            } else if (c < 0x800) {
                out[p++] = (byte) (0xC0 | (c >> 6));
                out[p++] = (byte) (0x80 | (c & 0x3F));
            } else if (isHighSurrogate(c) && i + 1 < length && isLowSurrogate(text.charAt(i + 1))) {
                int cp = 0x10000 + ((c - 0xD800) << 10) + (text.charAt(i + 1) - 0xDC00);
                out[p++] = (byte) (0xF0 | (cp >> 18));
                out[p++] = (byte) (0x80 | ((cp >> 12) & 0x3F));
                out[p++] = (byte) (0x80 | ((cp >> 6) & 0x3F));
                out[p++] = (byte) (0x80 | (cp & 0x3F));
                i++;
            } else if (isHighSurrogate(c) || isLowSurrogate(c)) {
                out[p++] = (byte) '?';
            } else {
                out[p++] = (byte) (0xE0 | (c >> 12));
                out[p++] = (byte) (0x80 | ((c >> 6) & 0x3F));
                out[p++] = (byte) (0x80 | (c & 0x3F));
            }
        }
        return out;
    }

    private static boolean isHighSurrogate(char c) {
        return c >= 0xD800 && c <= 0xDBFF;
    }

    private static boolean isLowSurrogate(char c) {
        return c >= 0xDC00 && c <= 0xDFFF;
    }

    /** Lowercase hex, from a table rather than {@code Character.forDigit} — one less emulated call. */
    static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(HEX[(b >> 4) & 0xF]).append(HEX[b & 0xF]);
        }
        return sb.toString();
    }
}
