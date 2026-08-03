package com.humanfactor.emf.repository.transport;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;

/**
 * Builds an {@link SSLContext} from a PKCS#12 keystore for the HTTPS transport (spec §14.7,
 * "transport security is required, not optional"). The returned context is initialized with
 * both key managers (the server's identity) and trust managers (the certificates a client
 * accepts), so one keystore can serve either side.
 *
 * <p>In production the server loads a keystore holding its private key + certificate, and
 * clients load a truststore holding the issuing CA; the same method serves both because the
 * unused half of the context is simply never exercised.
 */
public final class Tls {

    private Tls() {
    }

    public static SSLContext fromKeyStore(Path pkcs12, char[] password) {
        try (InputStream in = Files.newInputStream(pkcs12)) {
            KeyStore keyStore = KeyStore.getInstance("PKCS12");
            keyStore.load(in, password);

            KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            kmf.init(keyStore, password);

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(keyStore);

            SSLContext context = SSLContext.getInstance("TLS");
            context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), null);
            return context;
        } catch (Exception e) {
            throw new TransportException("cannot load TLS keystore " + pkcs12, e);
        }
    }
}
