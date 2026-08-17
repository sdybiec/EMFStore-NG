package com.humanfactor.emf.repository.clientkit.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

/**
 * A user-managed truststore of pinned/self-signed server certificates (P6 certificate management; drill-down
 * {@code vellum-rcp-model-repositories-vs-emfstore.md} §9.6) — the client counterpart to EMFStore's
 * {@code KeyStoreManager}. Backs a file-based PKCS#12 store the workbench persists, and builds the {@link SSLContext}
 * a TLS connection uses so a server whose certificate is not signed by a public CA (a self-hosted or self-signed
 * deployment) can still be trusted <b>after the user imports its certificate</b>.
 *
 * <p>Trust is <b>additive</b>: {@link #sslContext()} trusts a certificate when <em>either</em> the JDK's default trust
 * (public CAs) <em>or</em> this managed store accepts it — so importing a self-signed certificate never disables
 * normal public-CA validation. Import parses X.509 (PEM or DER); each entry is keyed by a user-chosen alias.
 */
public final class TrustStoreManager {

    private static final char[] EMPTY_PASSWORD = new char[0];

    private final Path storeFile;
    private final char[] password;

    /** A managed certificate for display: its alias and the certificate's subject, issuer, and validity window. */
    public record CertificateInfo(String alias, String subject, String issuer, Instant notBefore, Instant notAfter) {
    }

    public TrustStoreManager(Path storeFile) {
        this(storeFile, EMPTY_PASSWORD);
    }

    public TrustStoreManager(Path storeFile, char[] password) {
        this.storeFile = storeFile;
        this.password = password.clone();
    }

    /** Imports an X.509 certificate (PEM or DER) under {@code alias}, replacing any entry with that alias. Persists. */
    public void importCertificate(String alias, byte[] certificate) {
        if (alias == null || alias.isBlank()) {
            throw new IllegalArgumentException("a certificate alias is required");
        }
        try {
            X509Certificate cert = parse(certificate);
            KeyStore store = load();
            store.setCertificateEntry(alias.trim(), cert);
            save(store);
        } catch (GeneralSecurityException | IOException failed) {
            throw new IllegalArgumentException("could not import certificate '" + alias + "': " + failed.getMessage(),
                    failed);
        }
    }

    /** Imports the certificate in {@code certFile} under {@code alias}. */
    public void importCertificate(String alias, Path certFile) {
        try {
            importCertificate(alias, Files.readAllBytes(certFile));
        } catch (IOException unreadable) {
            throw new IllegalArgumentException("could not read certificate file " + certFile, unreadable);
        }
    }

    /** Removes the certificate stored under {@code alias}, if present. Persists. */
    public void deleteCertificate(String alias) {
        try {
            KeyStore store = load();
            if (store.containsAlias(alias)) {
                store.deleteEntry(alias);
                save(store);
            }
        } catch (GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("could not remove certificate '" + alias + "'", failed);
        }
    }

    /** The imported certificates, by alias, for the Certificates preference page. */
    public List<CertificateInfo> certificates() {
        List<CertificateInfo> infos = new ArrayList<>();
        try {
            KeyStore store = load();
            for (String alias : Collections.list(store.aliases())) {
                if (store.getCertificate(alias) instanceof X509Certificate cert) {
                    infos.add(new CertificateInfo(alias,
                            cert.getSubjectX500Principal().getName(),
                            cert.getIssuerX500Principal().getName(),
                            cert.getNotBefore().toInstant(),
                            cert.getNotAfter().toInstant()));
                }
            }
        } catch (GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("could not read the truststore", failed);
        }
        infos.sort((a, b) -> a.alias().compareToIgnoreCase(b.alias()));
        return infos;
    }

    /** Whether no certificates have been imported — so a TLS connection can use the JDK default trust unchanged. */
    public boolean isEmpty() {
        return certificates().isEmpty();
    }

    /**
     * An {@link SSLContext} whose trust is the union of the JDK default trust and this managed store: a certificate is
     * accepted when either trust manager accepts it. Use this for a TLS connection so imported (pinned/self-signed)
     * certificates are trusted without losing public-CA validation.
     */
    public SSLContext sslContext() {
        try {
            X509TrustManager systemTrust = defaultTrustManager(null); // JDK default trust anchors
            X509TrustManager managedTrust = defaultTrustManager(load()); // the imported certificates
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {new UnionTrustManager(systemTrust, managedTrust)}, null);
            return context;
        } catch (GeneralSecurityException | IOException failed) {
            throw new IllegalStateException("could not build an SSL context from the truststore", failed);
        }
    }

    // ---- internals -----------------------------------------------------------------------------------------------

    private KeyStore load() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("PKCS12");
        if (Files.exists(storeFile)) {
            try (InputStream in = Files.newInputStream(storeFile)) {
                store.load(in, password);
            }
        } else {
            store.load(null, password); // a fresh, empty store
        }
        return store;
    }

    private void save(KeyStore store) throws GeneralSecurityException, IOException {
        if (storeFile.getParent() != null) {
            Files.createDirectories(storeFile.getParent());
        }
        try (OutputStream out = Files.newOutputStream(storeFile)) {
            store.store(out, password);
        }
    }

    private static X509Certificate parse(byte[] certificate) throws CertificateException {
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        if (!(factory.generateCertificate(new java.io.ByteArrayInputStream(certificate)) instanceof X509Certificate x509)) {
            throw new CertificateException("not an X.509 certificate");
        }
        return x509;
    }

    /** The X509TrustManager over {@code store} (or the JDK default trust anchors when {@code store} is null). */
    private static X509TrustManager defaultTrustManager(KeyStore store) throws GeneralSecurityException {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(store);
        for (TrustManager tm : tmf.getTrustManagers()) {
            if (tm instanceof X509TrustManager x509) {
                return x509;
            }
        }
        throw new GeneralSecurityException("no X509TrustManager available");
    }

    /** Trusts a certificate when either the system trust or the managed trust accepts it. */
    private static final class UnionTrustManager implements X509TrustManager {
        private final X509TrustManager system;
        private final X509TrustManager managed;

        UnionTrustManager(X509TrustManager system, X509TrustManager managed) {
            this.system = system;
            this.managed = managed;
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            try {
                system.checkServerTrusted(chain, authType);
            } catch (CertificateException notPublic) {
                managed.checkServerTrusted(chain, authType); // an imported (pinned/self-signed) certificate
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            system.checkClientTrusted(chain, authType);
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            List<X509Certificate> issuers = new ArrayList<>();
            Collections.addAll(issuers, system.getAcceptedIssuers());
            Collections.addAll(issuers, managed.getAcceptedIssuers());
            return issuers.toArray(new X509Certificate[0]);
        }
    }
}
