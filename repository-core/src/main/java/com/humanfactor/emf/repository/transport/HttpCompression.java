package com.humanfactor.emf.repository.transport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * {@code gzip} for the JSON port, on both sides of the wire (spec §14.7).
 *
 * <h2>Why this is worth more than the transport choice</h2>
 * Measured on real payloads built through {@link WireCodec}: a 200-operation change package is 29,668 bytes of
 * JSON and 1,177 gzipped — <b>4%</b>. The same package in Hessian's binary encoding is 6,982 bytes, so gzipped
 * JSON is six times smaller than uncompressed binary, and within 9% of gzipped binary (1,081). A 500-element
 * project checkout goes 80,294 → 2,893. JSON compresses that well precisely because it is repetitive, which is
 * also why it is large. So on a low-bandwidth link the format is nearly irrelevant once this is on, and the
 * remaining reasons to prefer the Hessian transport are round trips and framing rather than bytes.
 *
 * <p>Below about 20 operations there is nothing to win — a two-operation package is 391 bytes and gzips to 247,
 * against a fixed ~20-byte header and the CPU to produce it — which is what {@link #MIN_WORTH_COMPRESSING} is
 * for.
 *
 * <h2>What is deliberately not compressed</h2>
 * Only the JSON request/response bodies. <b>Not the event stream</b>: gzip buffers, and an SSE stream that
 * buffers is no longer a notification channel. <b>Not blobs</b>: the store is content-addressed, so inflating an
 * upload before hashing would change what the hash identifies, and blob content is frequently compressed
 * already. Both fall outside this class because both write through {@code beginResponse(..., CHUNKED)} rather
 * than the JSON body path.
 */
public final class HttpCompression {

    /** The only coding this port negotiates. Universal, and already at 3–4% on Vellum's payloads. */
    public static final String GZIP = "gzip";

    /**
     * Bodies below this are sent as they are.
     *
     * <p>Not a tuning knob so much as an honesty threshold: gzip's header and trailer are ~20 bytes, and the
     * measured two-operation package only falls from 391 to 247. Compressing everything would spend CPU on both
     * ends of every {@code headOf} to save nothing that a low-bandwidth link would notice.
     */
    public static final int MIN_WORTH_COMPRESSING = 512;

    private HttpCompression() {
    }

    /** Whether {@code acceptEncoding} — the client's {@code Accept-Encoding} — admits gzip. */
    public static boolean accepts(String acceptEncoding) {
        if (acceptEncoding == null) {
            return false;
        }
        for (String coding : acceptEncoding.split(",")) {
            String name = coding.split(";")[0].trim();
            if (GZIP.equalsIgnoreCase(name)) {
                return !coding.replace(" ", "").contains(";q=0");
            }
        }
        return false;
    }

    /** Whether {@code contentEncoding} — a {@code Content-Encoding} header — declares a gzipped body. */
    public static boolean isGzipped(String contentEncoding) {
        return contentEncoding != null && GZIP.equalsIgnoreCase(contentEncoding.trim());
    }

    /**
     * The body as the handler should read it: inflated when the request declares gzip, unchanged otherwise.
     *
     * <p><b>This must be applied BEFORE the size cap, never after.</b> Every request-size ceiling in this
     * server counts bytes as they are read, so a cap wrapped around the compressed stream would be measuring
     * the wrong number — and a small compressed body inflating to gigabytes would pass a limit it never came
     * close to honouring. Inflating first makes the existing ceiling a ceiling on what the handler actually
     * allocates, which is what it was always meant to be; a zip bomb then trips it exactly like an oversized
     * plain body, at the same byte, with the same 413.
     */
    public static InputStream inflate(InputStream body, String contentEncoding) throws IOException {
        return isGzipped(contentEncoding) ? new GZIPInputStream(body) : body;
    }

    /** {@code bytes} gzipped. */
    public static byte[] deflate(byte[] bytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(32, bytes.length / 4));
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(bytes);
        }
        return out.toByteArray();
    }

    /** Whether a body of {@code length} bytes should be compressed for a peer whose header is {@code accept}. */
    public static boolean worthCompressing(String accept, int length) {
        return length >= MIN_WORTH_COMPRESSING && accepts(accept);
    }
}
