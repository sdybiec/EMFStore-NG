package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.governance.ResidencyRegistry;
import com.humanfactor.emf.repository.governance.ResidencyViolationException;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Data residency, enforced on the request path (PROD-16).
 *
 * <p><b>Why this test exists.</b> {@code ResidencyRegistry} shipped with a unit test proving
 * {@code requireServable} refuses the wrong region, and `docs/governance.md` said the check was "called before
 * serving a tenant". It was called nowhere: the registry was referenced by its own unit test and by no
 * production file in the tree. A sweep for public methods with no call site is what surfaced that, and the audit
 * ledger records the shape — a capability that exists, is tested, and is unreachable in the shipped server.
 *
 * <p>So the unit test alone was never the missing piece. What was missing is <em>this</em>: a test that goes
 * through {@link SecuredRepositoryService}, the class every request passes through, and would have failed on the
 * day the wiring was absent. It is deliberately written against the guarded surface rather than against
 * {@code ResidencyRegistry}, because the defect was never in the registry.
 */
class SecuredResidencyEnforcementTest {

    private static final String EU_PROJECT = "euCoProject";
    private static final String US_PROJECT = "acmeProject";
    private static final String UNOWNED_PROJECT = "unpinnedProject";

    /** Projects to their owning tenants — the boundary residency is asked about. */
    private static final Map<String, String> TENANT_OF =
            Map.of(EU_PROJECT, "euCo", US_PROJECT, "acme", UNOWNED_PROJECT, "nobody");

    private SessionManager sessions;
    private SessionId alice;
    private SecuredRepositoryService secured;

    @BeforeEach
    void setUp() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        sessions = new SessionManager(users);
        alice = sessions.login(new Credentials("alice", "pw")).id();
        RepositoryService rs = new RepositoryService(new InMemoryPersistenceProvider());
        secured = new SecuredRepositoryService(rs, sessions, new AclAuthorizationStrategy());

        // Three projects, shared by alice so she is their ADMIN — residency, not permission, is what varies.
        for (String p : new String[] {EU_PROJECT, US_PROJECT, UNOWNED_PROJECT}) {
            secured.share(alice, p, new InMemoryProject(), new LogMessage("alice", Instant.EPOCH, "seed"));
        }

        // This node is in eu-west. acme's data belongs in us-east; euCo's belongs here; "nobody" is unpinned.
        secured.withResidency(new ResidencyRegistry("eu-west").pin("acme", "us-east").pin("euCo", "eu-west"),
                projectId -> TENANT_OF.getOrDefault(projectId, "nobody"));
    }

    @Test
    void aTenantPinnedToAnotherRegionIsRefusedOnTheRequestPath() {
        ResidencyViolationException refused =
                assertThrows(ResidencyViolationException.class, () -> secured.checkout(alice, US_PROJECT));

        assertTrue(refused.getMessage().contains("acme"), "the message must name the tenant: " + refused.getMessage());
        assertTrue(refused.getMessage().contains("us-east"), "and the region it is pinned to");
        assertTrue(refused.getMessage().contains("eu-west"), "and the region it was accessed from");
    }

    @Test
    void aTenantPinnedToThisRegionIsServed() {
        assertDoesNotThrow(() -> secured.checkout(alice, EU_PROJECT));
    }

    @Test
    void anUnpinnedTenantIsServableAnywhere() {
        assertDoesNotThrow(() -> secured.checkout(alice, UNOWNED_PROJECT));
    }

    /**
     * The check lives in the one method every project-scoped call funnels through, so it is not a list of verbs
     * that has to be kept in step with the verb set. Reads, writes and administration are sampled here; if the
     * guard were bolted onto individual methods instead, this is the assertion that would start failing as verbs
     * were added — which is the whole reason it is not.
     */
    @Test
    void everyKindOfProjectScopedCallIsGuarded() {
        assertThrows(ResidencyViolationException.class, () -> secured.checkout(alice, US_PROJECT), "read");
        assertThrows(ResidencyViolationException.class, () -> secured.getBranches(alice, US_PROJECT), "history read");
        assertThrows(ResidencyViolationException.class,
                () -> secured.headOf(alice, US_PROJECT, Branch.DEFAULT), "branch head");
        assertThrows(ResidencyViolationException.class,
                () -> secured.listGrants(alice, US_PROJECT), "administration");
        assertThrows(ResidencyViolationException.class,
                () -> secured.acquireLock(alice, US_PROJECT), "lock");
    }

    /**
     * Residency is checked after authorization, deliberately. A caller who cannot read the project learns that
     * and nothing else — not which region the tenant is pinned to — so the guard cannot be used to probe the
     * residency map from outside.
     */
    @Test
    void anUnauthorizedCallerLearnsNothingAboutResidency() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("mallory", "pw");
        SessionManager otherSessions = new SessionManager(users);
        SessionId mallory = otherSessions.login(new Credentials("mallory", "pw")).id();
        SecuredRepositoryService sameServer = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), otherSessions, new AclAuthorizationStrategy())
                .withResidency(new ResidencyRegistry("eu-west").pin("acme", "us-east"),
                        projectId -> TENANT_OF.getOrDefault(projectId, "nobody"));

        assertThrows(AccessDeniedException.class, () -> sameServer.checkout(mallory, US_PROJECT));
    }

    /** Unconfigured, the guard is inert: a server that never calls {@code withResidency} behaves as before. */
    @Test
    void residencyIsOffUntilConfigured() {
        SecuredRepositoryService unconfigured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        unconfigured.share(alice, US_PROJECT, new InMemoryProject(), new LogMessage("alice", Instant.EPOCH, "seed"));

        assertDoesNotThrow(() -> unconfigured.checkout(alice, US_PROJECT));
    }

    /**
     * <b>Residency and the tenant lifecycle share one project-to-tenant field, so a second, different resolver
     * is refused rather than silently winning.</b>
     *
     * <h2>Why this is a test and not a comment</h2>
     *
     * Both {@code withResidency} and {@code withTenantLifecycle} take a resolver, and both wrote the same
     * field: whichever was called last decided the boundary for <em>both</em> controls while the other
     * caller's argument sat dead. The launcher passes one function to both, so nothing misbehaved — the defect
     * was that nothing could have told you if it had.
     *
     * <p>It surfaced from an injection that did not fire. Replacing the resolver the launcher hands
     * {@code wireResidency} reddened the integration residency test that configures no tenants and left the one
     * that configures {@code vellum.tenants} green, because installing a lifecycle afterwards overwrote the
     * injection with the real resolver. Two tests of the same control, disagreeing because of which of them
     * happened to install a second consumer.
     */
    @Test
    void aSecondDifferentTenantResolverIsRefusedRatherThanOverwritingTheFirst() {
        SecuredRepositoryService service = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        java.util.function.Function<String, String> boundary = TENANT_OF::get;

        service.withResidency(new ResidencyRegistry("eu-west"), boundary);

        IllegalStateException refused = assertThrows(IllegalStateException.class,
                () -> service.withTenantLifecycle(
                        new com.humanfactor.emf.repository.admin.tenant.TenantLifecycle(
                                new com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring(), null,
                                new com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog()),
                        projectId -> "somebody-else"),
                "a second consumer installed its own project-to-tenant resolver and the first caller's was "
                        + "silently replaced -- which is the state the residency javadoc says must not exist, "
                        + "reached without anything saying so");
        assertTrue(refused.getMessage().contains("withTenantLifecycle")
                        && refused.getMessage().contains("one answer"),
                "the refusal must name the caller that disagreed and why one answer is required: "
                        + refused.getMessage());
    }

    /** The same resolver twice is the launcher's own shape and must stay legal. */
    @Test
    void theSameResolverPassedToBothConsumersIsFine() {
        SecuredRepositoryService service = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, new AclAuthorizationStrategy());
        java.util.function.Function<String, String> boundary = TENANT_OF::get;

        service.withResidency(new ResidencyRegistry("eu-west").pin("acme", "us-east"), boundary);
        assertDoesNotThrow(() -> service.withResidency(new ResidencyRegistry("eu-west"), boundary),
                "re-installing residency with the same resolver was refused, so the guard is refusing the "
                        + "launcher's own shape rather than a disagreement");
    }
}
