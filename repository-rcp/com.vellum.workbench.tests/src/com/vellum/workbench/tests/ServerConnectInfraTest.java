package com.vellum.workbench.tests;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import com.vellum.workbench.ui.session.WorkbenchSession;
import org.eclipse.swtbot.swt.finder.finders.UIThreadRunnable;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
import org.junit.After;
import org.junit.Test;

/**
 * Infrastructure probe for the server-coupled scenario (test-scoped, ADR 0001: not shipped): boots the in-process
 * JDK-HttpServer repository and connects the workbench to it, proving the bnd-wrapped {@code repository-server}
 * resolves in the OSGi UI-test runtime and {@code com.sun.net.httpserver} is reachable. Once this is green,
 * {@code ServerCommitScenarioTest} drives the real Share → Commit dialog against the same stack.
 */
public class ServerConnectInfraTest extends WorkbenchBotTest {

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(null));
        if (server != null) {
            server.stop();
        }
    }

    @Test
    public void bootsInProcessServerAndConnects() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        int port = server.port();
        assertTrue("the in-process server bound a port", port > 0);

        RepositorySession session = RepositoryConnector.connect("localhost", port, false, "alice", "pw");
        UIThreadRunnable.syncExec((VoidResult) () -> WorkbenchSession.setRepositorySession(session));
        assertNotNull("the workbench connected to the in-process server", WorkbenchSession.repositorySession());
    }
}
