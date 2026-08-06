package com.humanfactor.emf.repository.transport.hessian;

import com.humanfactor.emf.repository.transport.TransportException;
import com.humanfactor.emf.repository.server.RepositoryEndpoint;

import com.caucho.hessian.io.SerializerFactory;

import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.util.ssl.SslContextFactory;

import jakarta.servlet.http.HttpServlet;

import javax.net.ssl.SSLContext;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Set;

/**
 * The <b>alternative</b> Jetty 12 deployment (spec §3.2): instead of {@link VellumHessianServlet}
 * wrapping the servlet-agnostic {@code HessianSkeleton}, this mounts <em>Caucho's own</em>
 * {@code com.caucho.hessian.server.HessianServlet} — the one that {@code extends
 * javax.servlet.http.HttpServlet} — after the <b>Eclipse Transformer</b> has ported it to
 * {@code jakarta.servlet.http.HttpServlet} (see {@link HessianJakartaTransformTest}).
 *
 * <p>The transformed Hessian jar is supplied as a {@link Path} (produce it with the
 * {@code transformer-maven-plugin} or the transformer CLI at build/deploy time). The transformer
 * rewrites only the five servlet-touching classes — {@code HessianServlet}, {@code BurlapServlet}, and
 * the {@code com.caucho.services.server} {@code Service}/{@code GenericService}/{@code ServiceContext}
 * — leaving the rest of Hessian byte-for-byte identical. So this loads <em>only those five</em> from the
 * transformed jar through a small child-first {@link ClassLoader} ({@link #TRANSFORMED_CLASSES}); every
 * other {@code com.caucho.*} class ({@code HessianSkeleton}, the {@code SerializerFactory} and its
 * {@code Serializer} registry) and {@code jakarta.servlet.*} delegate to the application loader.
 *
 * <p>That surgical split matters: Caucho's classloader-keyed {@code ContextSerializerFactory} validates
 * the serializer registry against <em>its own</em> {@code Serializer} interface, so a second copy of the
 * {@code io} package would fail ("StringValueSerializer does not implement Serializer"). Keeping one
 * copy of the {@code io} package (the application's) avoids that entirely — the transformed servlet
 * simply calls the ordinary {@link HessianDomainSerializerFactory} via {@code setSerializerFactory}. The
 * live {@link RepositoryEndpoint} is injected through Caucho's {@code setHome}/{@code setHomeAPI}, and the
 * servlet's own {@code init()} builds the skeleton from it. Functionally identical to
 * {@link JettyHessianServer}; the difference is purely which servlet class does the dispatch.
 */
public final class TransformedHessianServer {

    /** The context path the RPC servlet is mounted at. */
    public static final String RPC_PATH = "/rpc";

    private static final String HESSIAN_SERVLET = "com.caucho.hessian.server.HessianServlet";

    /** The exact set the Eclipse Transformer rewrites (javax→jakarta); everything else is identical. */
    private static final Set<String> TRANSFORMED_CLASSES = Set.of(
            "com.caucho.hessian.server.HessianServlet",
            "com.caucho.burlap.server.BurlapServlet",
            "com.caucho.services.server.Service",
            "com.caucho.services.server.GenericService",
            "com.caucho.services.server.ServiceContext");

    private final Server server;
    private final ServerConnector connector;
    private final URLClassLoader hessianLoader;

    public TransformedHessianServer(RepositoryEndpoint endpoint, int port, Path transformedHessianJar) {
        this(endpoint, port, transformedHessianJar, null);
    }

    /** Serves over HTTPS when {@code tls} is non-null (the production configuration), else plaintext. */
    public TransformedHessianServer(RepositoryEndpoint endpoint, int port, Path transformedHessianJar,
                                    SSLContext tls) {
        this.hessianLoader = childFirstLoader(transformedHessianJar);
        HttpServlet servlet = configuredServlet(endpoint);

        this.server = new Server();
        if (tls != null) {
            SslContextFactory.Server sslContextFactory = new SslContextFactory.Server();
            sslContextFactory.setSslContext(tls);
            this.connector = new ServerConnector(server,
                    new SslConnectionFactory(sslContextFactory, "http/1.1"), new HttpConnectionFactory());
        } else {
            this.connector = new ServerConnector(server, new HttpConnectionFactory());
        }
        connector.setPort(port);
        server.addConnector(connector);

        ServletContextHandler context = new ServletContextHandler("/");
        context.addServlet(servlet, RPC_PATH);
        server.setHandler(context);
    }

    /** Loads the transformed Caucho servlet and injects the live endpoint + domain serializers. */
    private HttpServlet configuredServlet(RepositoryEndpoint endpoint) {
        try {
            Class<?> servletClass = hessianLoader.loadClass(HESSIAN_SERVLET);
            HttpServlet servlet = (HttpServlet) servletClass.getConstructor().newInstance();

            // The io package (SerializerFactory + Serializer registry) is the application's single copy,
            // so the ordinary domain factory is exactly the right type for setSerializerFactory.
            servletClass.getMethod("setHome", Object.class).invoke(servlet, endpoint);
            servletClass.getMethod("setHomeAPI", Class.class).invoke(servlet, RepositoryEndpoint.class);
            servletClass.getMethod("setSerializerFactory", SerializerFactory.class)
                    .invoke(servlet, HessianDomainSerializerFactory.serializerFactory());
            return servlet;
        } catch (ReflectiveOperationException | ClassCastException e) {
            throw new TransportException("cannot wire the transformed Caucho HessianServlet from "
                    + "the supplied jar; is it the Eclipse-Transformer jakarta port of Hessian?", e);
        }
    }

    private static URLClassLoader childFirstLoader(Path transformedHessianJar) {
        try {
            URL transformed = transformedHessianJar.toUri().toURL();
            return new TransformedClassLoader(new URL[] {transformed},
                    TransformedHessianServer.class.getClassLoader());
        } catch (Exception e) {
            throw new TransportException("cannot open transformed Hessian jar " + transformedHessianJar, e);
        }
    }

    public TransformedHessianServer start() {
        try {
            server.start();
        } catch (Exception e) {
            throw new TransportException("cannot start transformed-Hessian Jetty server", e);
        }
        return this;
    }

    public void stop() {
        try {
            server.stop();
        } catch (Exception e) {
            throw new TransportException("cannot stop transformed-Hessian Jetty server", e);
        } finally {
            try {
                hessianLoader.close();
            } catch (Exception ignored) {
                // best-effort release of the jar handle
            }
        }
    }

    /** The bound port (the ephemeral one when constructed with {@code 0}). */
    public int port() {
        return connector.getLocalPort();
    }

    /**
     * Child-first for exactly the {@linkplain #TRANSFORMED_CLASSES five transformed classes}, so those
     * bind to the jakarta-ported jar; everything else — the rest of {@code com.caucho.*} (the single
     * {@code io} serializer package included), {@code jakarta.servlet.*}, the JDK, and the domain and
     * endpoint types — delegates to the parent, so the servlet shares the container's
     * {@code jakarta.servlet} API and the application's one Hessian {@code io} copy.
     */
    private static final class TransformedClassLoader extends URLClassLoader {

        TransformedClassLoader(URL[] urls, ClassLoader parent) {
            super(urls, parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    loaded = TRANSFORMED_CLASSES.contains(name) ? findClass(name) : super.loadClass(name, false);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }
    }
}
