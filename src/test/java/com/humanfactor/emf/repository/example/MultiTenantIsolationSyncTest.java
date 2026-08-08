package com.humanfactor.emf.repository.example;

import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AccessDeniedException;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota;
import com.humanfactor.emf.repository.server.resolver.MapTenantResolver;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.quota.TenantQuotaExceededException;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.humanfactor.emf.repository.api.CheckoutResult;

/**
 * The tutorial's multi-tenancy story (spec §13.2): one {@link SecuredRepositoryService} — a shared SaaS
 * control plane — serves two tenants, <b>Acme</b> and <b>Globex</b>, and keeps them walled off from each
 * other on the two axes a tenant must never leak across. <b>Data isolation</b> — a tenant's projects are
 * owned through the per-project ACL, so a caller from another tenant, however well authenticated, is refused
 * every read and write (and the refusal doesn't confirm the project exists). <b>Budget isolation</b> — a
 * {@link MapTenantResolver} charges every commit to the caller's tenant, and a tenant-keyed
 * {@link InMemoryTenantQuota} gives each tenant its <em>own</em> aggregate budget, so one tenant hammering
 * its ceiling can't starve the other.
 *
 * <p>Membership: {@code alice} and {@code dave} are Acme; {@code grace} is Globex. Every identity is a real
 * authenticated user of the same server — tenancy is the boundary drawn <em>over</em> those identities.
 */
class MultiTenantIsolationSyncTest {

    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("system", Instant.ofEpochSecond(1_700), "edit");

    private SessionManager sessions;
    private AclAuthorizationStrategy acl;
    private InMemoryTenantQuota tenantQuota;
    private SecuredRepositoryService service;

    @BeforeEach
    void oneServerTwoTenants() {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy()
                .addUser("alice", "pw").addUser("dave", "pw")   // tenant "acme"
                .addUser("grace", "pw");                        // tenant "globex"
        sessions = new SessionManager(users);
        acl = new AclAuthorizationStrategy();
        // A tenant-keyed budget of two commits each — the SAME quota object, but keyed by tenant, so Acme and
        // Globex draw from separate pools.
        tenantQuota = InMemoryTenantQuota.ofMaxCommits(2);
        service = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl)
                .withTenantQuota(tenantQuota, new MapTenantResolver(
                        Map.of("alice", "acme", "dave", "acme", "grace", "globex"), "globex"));
    }

    @Test
    void oneTenantCannotTouchAnotherTenantsData() {
        SessionId alice = login("alice");   // Acme
        SessionId grace = login("grace");   // Globex

        // Acme's alice shares her library — sharing makes her its ADMIN owner in the ACL.
        Version acme = service.share(alice, "acme-library", library("Acme Archives"), log);

        // Globex's grace is a fully authenticated user of the same server, but she has no role on Acme's
        // project, so every read and write is refused — the tenant boundary holds across authenticated users.
        assertThrows(AccessDeniedException.class, () -> service.checkout(grace, "acme-library"));
        assertThrows(AccessDeniedException.class, () -> service.headOf(grace, "acme-library", Branch.DEFAULT));
        assertThrows(AccessDeniedException.class, () ->
                service.commit(grace, "acme-library", Branch.DEFAULT, acme.id(), retitle("globex was here"), log));

        // The refusal is authorization, not existence: a project grace has never heard of is refused the same
        // way as one she simply can't reach — so the wall never leaks which projects a neighbour owns.
        assertThrows(AccessDeniedException.class, () -> service.checkout(grace, "acme-secret-roadmap"));

        // And the isolation is symmetric: grace runs her own tenant's library freely, while alice is shut out.
        Version globex = service.share(grace, "globex-library", library("Globex Library"), log);
        assertEquals("Globex Library", name(service.checkout(grace, "globex-library")));
        assertThrows(AccessDeniedException.class, () -> service.checkout(alice, "globex-library"));
    }

    @Test
    void eachTenantHasItsOwnCommitBudget() {
        SessionId alice = login("alice");   // Acme
        SessionId grace = login("grace");   // Globex

        Version a0 = service.share(alice, "acme-library", library("Acme Archives"), log);   // share is free
        Version g0 = service.share(grace, "globex-library", library("Globex Library"), log);

        // Acme spends its whole two-commit budget.
        Version a1 = service.commit(alice, "acme-library", Branch.DEFAULT, a0.id(), retitle("Acme rev 1"), log);
        service.commit(alice, "acme-library", Branch.DEFAULT, a1.id(), retitle("Acme rev 2"), log);

        // Acme's third commit is refused — its tenant ceiling is exhausted.
        assertThrows(TenantQuotaExceededException.class, () ->
                service.commit(alice, "acme-library", Branch.DEFAULT, a1.id(), retitle("Acme rev 3"), log));

        // Globex's identical budget is untouched by Acme's spending — grace still commits.
        service.commit(grace, "globex-library", Branch.DEFAULT, g0.id(), retitle("Globex rev 1"), log);

        // Each tenant's confirmed usage is its own: Acme full at 2, Globex at 1.
        assertEquals(2, service.tenantQuotaUsage(alice).commits());
        assertEquals(1, service.tenantQuotaUsage(grace).commits());
    }

    @Test
    void teammatesInOneTenantShareThatTenantsProjectAndBudget() {
        SessionId alice = login("alice");   // Acme
        SessionId dave = login("dave");     // Acme, alice's teammate

        Version a0 = service.share(alice, "acme-library", library("Acme Archives"), log);
        service.grantAccess(alice, "acme-library", "dave", Role.WRITER); // alice (ADMIN) lets her teammate write

        // Alice and dave collaborate on the one project, and both commits draw down the ONE Acme budget.
        Version a1 = service.commit(alice, "acme-library", Branch.DEFAULT, a0.id(), retitle("alice's edit"), log);
        service.commit(dave, "acme-library", Branch.DEFAULT, a1.id(), retitle("dave's edit"), log); // 2/2

        // The tenant budget is now spent by the pair together — dave's third commit is refused just as alice's
        // would be: the budget is the tenant's, not the identity's.
        assertThrows(TenantQuotaExceededException.class, () ->
                service.commit(dave, "acme-library", Branch.DEFAULT, a1.id(), retitle("dave's second edit"), log));
        assertEquals(2, service.tenantQuotaUsage(dave).commits());
    }

    // ---- helpers ---------------------------------------------------------------

    private SessionId login(String user) {
        return sessions.login(new Credentials(user, "pw")).id();
    }

    private InMemoryProject library(String name) {
        InMemoryProject project = new InMemoryProject();
        ModelElement lib = ModelElement.create(ModelElementId.fromString("library"), "Library");
        lib.setAttribute("name", name);
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(lib);
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }

    private String name(CheckoutResult checkout) {
        return (String) checkout.project().element(ModelElementId.fromString("library")).getAttribute("name");
    }
}
