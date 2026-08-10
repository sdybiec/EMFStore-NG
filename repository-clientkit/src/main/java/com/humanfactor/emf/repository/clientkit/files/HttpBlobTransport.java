package com.humanfactor.emf.repository.clientkit.files;

import com.humanfactor.emf.repository.api.BlobRef;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;
import java.util.Objects;

/**
 * Production {@link BlobTransport} over {@link RepositoryHttpClient}: {@code putBlob} ({@code POST /blobs}, streamed
 * and deduplicated server-side) and {@code getBlob} ({@code GET /blobs/{hash}}). Lives in
 * {@code com.humanfactor.emf.repository.clientkit}, which depends only on {@code repository-client} — never
 * {@code repository-server} (ADR 0001).
 */
public final class HttpBlobTransport implements BlobTransport {

    private final RepositoryHttpClient client;

    public HttpBlobTransport(RepositoryHttpClient client) {
        this.client = Objects.requireNonNull(client, "client");
    }

    @Override
    public String putBlob(byte[] bytes) {
        return client.putBlob(bytes).hash();
    }

    @Override
    public byte[] getBlob(String hash) {
        try {
            return client.getBlob(new BlobRef(hash));
        } catch (IllegalArgumentException absent) {
            // The server answers a missing blob with 404, which the client maps to IllegalArgumentException.
            // Report it as "absent" (null) so BlobService.open raises a clean BlobUnavailableException; genuine
            // transport and access-denied failures are other exception types and propagate unchanged.
            return null;
        }
    }
}
