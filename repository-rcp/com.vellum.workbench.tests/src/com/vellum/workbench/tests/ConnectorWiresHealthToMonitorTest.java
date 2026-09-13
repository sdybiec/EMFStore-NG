package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.humanfactor.emf.repository.clientkit.net.ConnectivityMonitor;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.transport.http.server.RepositoryHttpServer;
import com.vellum.workbench.ui.session.RepositoryConnector;
import com.vellum.workbench.ui.session.RepositorySession;
import org.junit.After;
import org.junit.Test;

/**
 * The connector's own wiring, end to end over a real socket: a connected session's
 * {@link com.humanfactor.emf.repository.client.health.ClientHealth} drives its {@link ConnectivityMonitor}.
 *
 * <p>Every call here goes <em>straight to the gateway</em>, never through {@code WorkbenchSession.traced}. That is
 * the whole point. {@code traced} catches around each call and reports the outcome to the monitor itself, so a test
 * that went through it would pass with the health wiring deleted — it would be testing the older of the two paths
 * and reporting on the newer. With {@code traced} out of the picture the health is the only route from a failed
 * round trip to the monitor, and the assertions below fail if {@code connectivity.follow(health)} is removed from
 * {@link RepositoryConnector}.
 *
 * <p>No workbench and no SWT: this is the connector as a plain object, the way {@code WorkbenchContextTest} treats
 * the context. It lives in this fragment rather than in the kit because the thing under test is the wiring the RCP
 * performs, which exists nowhere else.
 */
public final class ConnectorWiresHealthToMonitorTest {

    private RepositoryHttpServer server;

    @After
    public void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    private RepositorySession connect() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        server = new RepositoryHttpServer(secured, sessions, 0).start();
        return RepositoryConnector.connect("localhost", server.port(), false, "alice", "pw");
    }

    @Test
    public void aDeadServerTakesTheMonitorOfflineWithoutAnyoneCatching() {
        RepositorySession session = connect();
        ConnectivityMonitor monitor = session.connectivity();
        assertNotNull("the connector attached a health to this session", session.health());
        assertTrue("a freshly connected session is online", monitor.isOnline());

        server.stop();
        server = null;

        try {
            session.repositories().listProjects(new SessionId("any-token"));
            fail("a call to a stopped server should not have succeeded");
        } catch (RuntimeException expected) {
            // The workbench does not classify this. The transport already knows the round trip did not complete.
        }

        assertEquals(Boolean.FALSE, session.health().lastExchangeReachedTheServer());
        assertTrue("the monitor followed the health down", monitor.isOffline());
    }

    /**
     * The distinction the shared classifier exists to make, exercised over a real socket rather than over a
     * hand-made throwable: a rejected session token is a <em>response</em>. Treating it as absence would take a
     * perfectly reachable workbench offline every time a token expired.
     *
     * <p>Only the health assertion below carries weight. The monitor is already {@code ONLINE} when the refusal
     * arrives and the health reports changes only, so no transition is available to observe and the monitor
     * assertion is a negative — it would catch a refusal that drove the state <em>down</em>, and nothing else.
     * Said plainly here because a green test that checks nothing is worse than no test: the wiring itself is
     * falsified by {@link #aDeadServerTakesTheMonitorOfflineWithoutAnyoneCatching}, not by this.
     */
    @Test
    public void aServerThatRefusesTheCallIsStillAServerThatAnswered() {
        RepositorySession session = connect();

        try {
            session.repositories().listProjects(new SessionId("not-a-real-session"));
        } catch (RuntimeException refused) {
            // Expected: the server answered, and what it said was no.
        }

        assertEquals("a refused call still completed a round trip",
                Boolean.TRUE, session.health().lastExchangeReachedTheServer());
        assertFalse("a refusal is not a disconnection", session.connectivity().isOffline());
    }
}
