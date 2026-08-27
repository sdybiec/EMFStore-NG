package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.transport.http.client.RepositoryHttpClient;

/**
 * Seam that turns credentials into a live {@link SessionId} (offline-client spec §4.4, §13.4).
 * The production binding wraps {@link RepositoryHttpClient#login}; tests supply a fake.
 */
@FunctionalInterface
public interface SessionAuthenticator {

    SessionId authenticate(Credentials credentials);

    /** Production binding: authenticate over an HTTP client's {@code login} route. */
    static SessionAuthenticator http(RepositoryHttpClient client) {
        return creds -> new SessionId(client.login(creds.username(), creds.password()));
    }
}
