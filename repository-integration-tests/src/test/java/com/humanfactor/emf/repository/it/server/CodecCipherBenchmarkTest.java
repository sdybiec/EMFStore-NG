package com.humanfactor.emf.repository.it.server;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.it.client.GutenbergFixture;
import com.humanfactor.emf.repository.crypto.AesGcmCipherSuite;
import com.humanfactor.emf.repository.crypto.ChaCha20CipherSuite;
import com.humanfactor.emf.repository.crypto.CipherSuite;
import com.humanfactor.emf.repository.crypto.HybridPayloadCipher;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.PayloadCipher;
import com.humanfactor.emf.repository.crypto.PostQuantumCipherSuite;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.codec.JavaSerializationVersionCodec;
import com.humanfactor.emf.repository.server.codec.VersionCodec;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Snapshot;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Codec &amp; cipher comparison</b> (spec §12, §14.5, §14.6): every deployment asks "which storage format,
 * and what does encryption-at-rest cost?" — but the three codecs and four cipher suites in the tree have no
 * throughput coverage. This benchmarks a real {@link GutenbergFixture} version (a {@code v0} carrying the
 * whole model as its snapshot) through three stages:
 *
 * <ul>
 *   <li><b>plaintext codecs</b> — {@link JavaSerializationVersionCodec} vs {@link BinaryVersionCodec}:
 *       encoded size and encode/decode throughput (the serialization-format cost).</li>
 *   <li><b>cipher throughput</b> — sealing/opening the binary payload under AES-GCM-256,
 *       ChaCha20-Poly1305, a hybrid (defense-in-depth), and the post-quantum suite: seal/open MB/s and the
 *       per-record size overhead (nonce + tag).</li>
 *   <li><b>encryption-at-rest overhead</b> — the full {@link EncryptingVersionCodec} over binary vs plain
 *       binary, as the % an operator pays to seal at the storage boundary.</li>
 * </ul>
 *
 * Correctness is asserted (every codec and cipher round-trips, and binary stays more compact than Java
 * serialization); the comparison is in the printed numbers. Cipher MB/s is most representative on the large
 * payload: each {@code seal}/{@code open} constructs its {@link javax.crypto.Cipher} afresh, a fixed per-call
 * cost that dominates a small payload and inverts the AES-vs-ChaCha ordering the large one shows.
 *
 * <p>Opt-in: {@code mvn -q test -Dtest=CodecCipherBenchmarkTest -Dvellum.bench=true}
 * ({@code -Dvellum.bench.large=true} adds the real dataset). Tunable: {@code -Dvellum.bench.iters} (200).
 */
@EnabledIfSystemProperty(named = "vellum.bench", matches = "true")
class CodecCipherBenchmarkTest {

    private final int smallBooks = Integer.getInteger("vellum.bench.modelBooks", 2_000);
    private final boolean includeLarge = Boolean.getBoolean("vellum.bench.large");
    private final int itersKnob = Integer.getInteger("vellum.bench.iters", 200);

    private final LogMessage log = new LogMessage("bench", Instant.ofEpochSecond(1_700), "codec-cipher");

    @Test
    void benchmarkCodecsAndCiphers() throws Exception {
        List<GutenbergFixture> fixtures = new ArrayList<>();
        fixtures.add(GutenbergFixture.small(smallBooks));
        if (includeLarge) {
            fixtures.add(GutenbergFixture.real());
        } else {
            System.out.println("\n(real dataset skipped — add -Dvellum.bench.large=true to include gutenberg.library)");
        }

        for (GutenbergFixture fx : fixtures) {
            boolean large = fx.dataset() == GutenbergFixture.Dataset.REAL_LARGE;
            int iters = large ? Math.min(30, itersKnob) : itersKnob;
            Version version = version0(fx);
            System.out.printf("%n==== codec & cipher: %s — %,d elements ====%n", fx.label(), fx.elementCount());

            // ---- Part A: plaintext codecs ----
            System.out.printf("  codecs (plaintext):     %-22s %-10s %-14s %-14s%n",
                    "format", "size", "encode", "decode");
            codecRow("java-serialization", new JavaSerializationVersionCodec(), version, iters);
            double[] binary = codecRow("binary", new BinaryVersionCodec(), version, iters);
            assertTrue(new BinaryVersionCodec().encode("p", version).length
                            < new JavaSerializationVersionCodec().encode("p", version).length,
                    "the binary codec should encode more compactly than java serialization");

            // ---- Part B: cipher throughput over the binary payload ----
            byte[] plain = new BinaryVersionCodec().encode("p", version);
            System.out.printf("  ciphers over %s binary: %-18s %-12s %-13s %-13s%n",
                    humanBytes(plain.length), "suite", "overhead", "seal", "open");
            cipherRow("aes-gcm-256", suiteCipher(new AesGcmCipherSuite()), plain, iters);
            cipherRow("chacha20-poly1305", suiteCipher(new ChaCha20CipherSuite()), plain, iters);
            cipherRow("hybrid(aes+chacha)",
                    new HybridPayloadCipher(suiteCipher(new AesGcmCipherSuite()), suiteCipher(new ChaCha20CipherSuite())),
                    plain, iters);
            cipherRow("post-quantum", suiteCipher(new PostQuantumCipherSuite()), plain, iters);

            // ---- Part C: encryption-at-rest overhead (full codec) ----
            InMemoryTenantKeyring keyring = new InMemoryTenantKeyring().withTenant("t"); // default AES-GCM suite
            VersionCodec encrypting = new EncryptingVersionCodec(new BinaryVersionCodec(), keyring, p -> "t");
            double encEncode = meanNs(iters, () -> encrypting.encode("p", version));
            byte[] sealed = encrypting.encode("p", version);
            double encDecode = meanNs(iters, () -> encrypting.decode("p", sealed));
            System.out.printf("  encryption at rest: binary→AES-GCM adds %+.0f%% encode / %+.0f%% decode "
                            + "(%s → %s on disk)%n",
                    (encEncode / binary[0] - 1) * 100, (encDecode / binary[1] - 1) * 100,
                    humanBytes(plain.length), humanBytes(sealed.length));
        }
    }

    /** Times encode/decode for a plaintext codec; prints the row and returns {encodeNs, decodeNs} mean. */
    private double[] codecRow(String name, VersionCodec codec, Version version, int iters) {
        byte[] encoded = codec.encode("p", version);
        assertEquals(version.id(), codec.decode("p", encoded).id(), name + " must round-trip");
        double encodeNs = meanNs(iters, () -> codec.encode("p", version));
        double decodeNs = meanNs(iters, () -> codec.decode("p", encoded));
        System.out.printf("    %-22s %-10s %-14s %-14s%n", name, humanBytes(encoded.length),
                msWithRate(encodeNs, encoded.length), msWithRate(decodeNs, encoded.length));
        return new double[] {encodeNs, decodeNs};
    }

    /** Times seal/open for a cipher over {@code plain}; prints the row (overhead bytes, seal/open MB/s). */
    private void cipherRow(String name, PayloadCipher cipher, byte[] plain, int iters) {
        byte[] sealed = cipher.seal(plain);
        assertArrayEquals(plain, cipher.open(sealed), name + " must round-trip");
        assertTrue(sealed.length >= plain.length, name + " ciphertext carries nonce + tag");
        double sealNs = meanNs(iters, () -> cipher.seal(plain));
        double openNs = meanNs(iters, () -> cipher.open(sealed));
        System.out.printf("    %-18s %-12s %-13s %-13s%n", name,
                "+" + (sealed.length - plain.length) + " B", mbPerSec(plain.length, sealNs), mbPerSec(plain.length, openNs));
    }

    // ---- helpers --------------------------------------------------------------

    private Version version0(GutenbergFixture fx) {
        return new Version(VersionId.of("v0"), Branch.DEFAULT, 0, null, null,
                new ChangePackage(List.of(), log), Snapshot.of(fx.copy()));
    }

    private static PayloadCipher suiteCipher(CipherSuite suite) {
        return suite.newCipher(suite.generateKey());
    }

    /** Mean nanoseconds over {@code iters} runs after a short warmup. */
    private static double meanNs(int iters, Runnable body) {
        int warm = Math.min(10, Math.max(1, iters / 10));
        for (int i = 0; i < warm; i++) {
            body.run();
        }
        long total = 0;
        for (int i = 0; i < iters; i++) {
            long t = System.nanoTime();
            body.run();
            total += System.nanoTime() - t;
        }
        return total / (double) iters;
    }

    private static String msWithRate(double ns, long bytes) {
        return String.format("%.3f ms (%s)", ns / 1e6, mbPerSec(bytes, ns));
    }

    private static String mbPerSec(long bytes, double ns) {
        return String.format("%,.0f MB/s", bytes / (ns / 1e9) / (1024.0 * 1024.0));
    }

    private static String humanBytes(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format("%.1f KB", bytes / 1024.0);
    }
}
