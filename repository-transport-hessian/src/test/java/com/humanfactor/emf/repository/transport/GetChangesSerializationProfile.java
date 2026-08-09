package com.humanfactor.emf.repository.transport;

import com.humanfactor.emf.repository.transport.hessian.HessianDomainSerializerFactory;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.operation.CompositeOperation;
import com.humanfactor.emf.repository.operation.CreateDeleteOperation;
import com.humanfactor.emf.repository.operation.MultiReferenceOperation;
import com.humanfactor.emf.repository.operation.SingleReferenceOperation;

import com.caucho.hessian.io.Hessian2Input;
import com.caucho.hessian.io.Hessian2Output;
import com.caucho.hessian.io.SerializerFactory;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A single-thread profiling harness for the {@code getChanges} serialization path — exactly what the
 * RPC transport does when it ships a change set back: {@code Hessian2Output.writeObject(List<Operation>)}
 * on the server, {@code Hessian2Input.readObject()} on the client, both through
 * {@link HessianDomainSerializerFactory}. It builds a change set of {@code -Dops} operations (the full
 * taxonomy, tiled, with shared {@link ModelElementId}s), then times encode and decode separately and
 * prints throughput. Meant to run under Java Flight Recorder so {@code jfr view hot-methods} names the
 * bottleneck; the encode/decode split lets you point JFR at one phase at a time via {@code -Dmode}.
 *
 * <pre>
 * mvn -q test-compile
 * java -XX:StartFlightRecording=filename=enc.jfr,settings=profile \
 *      -Dmode=encode -cp &lt;cp&gt; com.humanfactor.emf.repository.transport.GetChangesSerializationProfile
 * jfr view hot-methods enc.jfr
 * </pre>
 */
public final class GetChangesSerializationProfile {

    public static void main(String[] args) throws Exception {
        int ops = Integer.getInteger("ops", 2_000);
        int iters = Integer.getInteger("iters", 12_000);
        int warmup = Integer.getInteger("warmup", 3_000);
        String mode = System.getProperty("mode", "both"); // encode | decode | both
        boolean doEncode = mode.equals("encode") || mode.equals("both");
        boolean doDecode = mode.equals("decode") || mode.equals("both");

        List<AbstractOperation> payload = payload(ops);
        SerializerFactory factory = HessianDomainSerializerFactory.serializerFactory();
        byte[] encoded = encode(payload, factory);

        System.out.printf("payload: %d operations, %d encoded bytes (%.1f bytes/op), mode=%s%n",
                payload.size(), encoded.length, encoded.length / (double) payload.size(), mode);

        for (int i = 0; i < warmup; i++) { // JIT warmup — only the phase(s) under measurement
            if (doEncode) {
                encode(payload, factory);
            }
            if (doDecode) {
                consume(decode(encoded, factory));
            }
        }

        if (doEncode) {
            long t0 = System.nanoTime();
            long bytes = 0;
            for (int i = 0; i < iters; i++) {
                bytes += encode(payload, factory).length;
            }
            report("encode", iters, ops, bytes, System.nanoTime() - t0);
        }
        if (doDecode) {
            long t0 = System.nanoTime();
            for (int i = 0; i < iters; i++) {
                consume(decode(encoded, factory));
            }
            report("decode", iters, ops, (long) encoded.length * iters, System.nanoTime() - t0);
        }
    }

    private static void report(String phase, int iters, int ops, long bytes, long elapsedNs) {
        double seconds = elapsedNs / 1e9;
        double perGraphUs = elapsedNs / 1e3 / iters;
        System.out.printf("%-7s  %,d graphs  %,d ops  %6.1f graphs/s  %,.0f ops/s  "
                        + "%6.2f us/graph  %6.1f ns/op  %5.1f MB/s%n",
                phase, iters, (long) iters * ops, iters / seconds, (long) iters * ops / seconds,
                perGraphUs, elapsedNs / (double) ((long) iters * ops), bytes / 1e6 / seconds);
    }

    // ---- the serialization under test (identical to the RPC skeleton path) -----

    private static byte[] encode(Object graph, SerializerFactory factory) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream(4096);
        Hessian2Output out = new Hessian2Output(buffer);
        out.setSerializerFactory(factory);
        out.writeObject(graph);
        out.flush();
        out.close();
        return buffer.toByteArray();
    }

    private static Object decode(byte[] bytes, SerializerFactory factory) throws IOException {
        Hessian2Input in = new Hessian2Input(new ByteArrayInputStream(bytes));
        in.setSerializerFactory(factory);
        Object graph = in.readObject();
        in.close();
        return graph;
    }

    @SuppressWarnings("unused")
    private static volatile Object sink;

    private static void consume(Object o) {
        sink = o;
    }

    // ---- a representative change set --------------------------------------------

    private static List<AbstractOperation> payload(int ops) {
        ModelElementId book = ModelElementId.fromString("book");
        ModelElementId author = ModelElementId.fromString("author"); // shared across every tile
        List<AbstractOperation> out = new ArrayList<>(ops);
        int tile = 0;
        while (out.size() < ops) {
            ModelElement created = ModelElement.create(author, "Author");
            created.setAttribute("name", "Ada");
            created.setAttribute("works", 7);
            List<AbstractOperation> taxonomy = List.of(
                    new AttributeOperation(book, "title" + tile, null, "EMF"),
                    new CreateDeleteOperation(created, false),
                    new SingleReferenceOperation(book, "editor", null, author),
                    new MultiReferenceOperation(book, "authors", true, 0, List.of(author)),
                    new CompositeOperation(List.of(
                            new AttributeOperation(book, "subtitle", null, "v" + tile),
                            new AttributeOperation(book, "subtitle", "v" + tile, "w" + tile))));
            for (AbstractOperation op : taxonomy) {
                if (out.size() < ops) {
                    out.add(op);
                }
            }
            tile++;
        }
        return out;
    }

    private GetChangesSerializationProfile() {
    }
}
