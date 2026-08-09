package com.humanfactor.emf.repository.transport.hessian;

import com.caucho.hessian.server.HessianSkeleton;

import jakarta.servlet.http.HttpServlet;

import org.eclipse.transformer.Transformer;
import org.eclipse.transformer.cli.JakartaTransformerCLI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Empirical proof of the "the {@code javax} → {@code jakarta} port is a trivial string replacement"
 * claim: the <b>Eclipse Transformer</b> is run (embedded, no {@code System.exit}) over the Caucho
 * {@code hessian} jar, and Caucho's own {@code com.caucho.hessian.server.HessianServlet} — which
 * {@code extends javax.servlet.http.HttpServlet} in the input — comes out
 * {@code extends jakarta.servlet.http.HttpServlet}, loadable as a real Jakarta servlet.
 *
 * <p>This is the transform half of the "transformer + Jetty 12" deployment story. Note it is the path
 * you take only if you insist on subclassing Caucho's servlet; the {@linkplain JettyHessianDeploymentTest
 * actual deployment} needs no transform, because {@link com.humanfactor.emf.repository.transport.hessian.server.VellumHessianServlet VellumHessianServlet} wraps the
 * servlet-agnostic {@link HessianSkeleton} and is Jakarta-native to begin with.
 */
class HessianJakartaTransformTest {

    private static final String SERVLET_ENTRY = "com/caucho/hessian/server/HessianServlet.class";

    @Test
    void theTransformerPortsCauchoHessianServletFromJavaxToJakarta(@TempDir Path work) throws Exception {
        Path hessianJar = jarOf(HessianSkeleton.class);       // the input com.caucho:hessian jar
        Path jakartaApiJar = jarOf(HttpServlet.class);        // jakarta.servlet-api, for linking the output
        Path out = work.resolve("hessian-jakarta.jar");

        // Before: Caucho's servlet is bound to the javax namespace.
        assertTrue(containsUtf8(classBytes(hessianJar, SERVLET_ENTRY), "javax/servlet/http/HttpServlet"),
                "the input HessianServlet should reference javax.servlet");

        // Run the Eclipse Transformer's Jakarta profile embedded (run(), not main() → no System.exit).
        ByteArrayOutputStream quiet = new ByteArrayOutputStream();
        try (PrintStream sink = new PrintStream(quiet, true, StandardCharsets.UTF_8)) {
            Transformer.ResultCode rc = new JakartaTransformerCLI(
                    sink, sink, hessianJar.toString(), out.toString(), "-o").run();
            assertEquals(Transformer.ResultCode.SUCCESS_RC, rc, quiet.toString(StandardCharsets.UTF_8));
        }

        // After (bytes): the javax reference is gone, replaced by jakarta.
        byte[] transformed = classBytes(out, SERVLET_ENTRY);
        assertTrue(containsUtf8(transformed, "jakarta/servlet/http/HttpServlet"),
                "the transformed HessianServlet should reference jakarta.servlet");
        assertFalse(containsUtf8(transformed, "javax/servlet/http/HttpServlet"),
                "the transformed HessianServlet should no longer reference javax.servlet");

        // After (types): it loads and links as a genuine jakarta.servlet.http.HttpServlet subclass.
        try (URLClassLoader isolated = new URLClassLoader(
                new URL[] {out.toUri().toURL(), jakartaApiJar.toUri().toURL()},
                ClassLoader.getPlatformClassLoader())) {
            Class<?> servlet = isolated.loadClass("com.caucho.hessian.server.HessianServlet");
            assertEquals("jakarta.servlet.http.HttpServlet", servlet.getSuperclass().getName());
        }
    }

    private static Path jarOf(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    private static byte[] classBytes(Path jar, String entry) throws Exception {
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            ZipEntry e = zip.getEntry(entry);
            if (e == null) {
                throw new IllegalStateException(entry + " not found in " + jar);
            }
            try (var in = zip.getInputStream(e)) {
                return in.readAllBytes();
            }
        }
    }

    /** True if {@code needle} appears as a UTF-8 byte run in {@code haystack} (class-file constant pool). */
    private static boolean containsUtf8(byte[] haystack, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i <= haystack.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (haystack[i + j] != n[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
