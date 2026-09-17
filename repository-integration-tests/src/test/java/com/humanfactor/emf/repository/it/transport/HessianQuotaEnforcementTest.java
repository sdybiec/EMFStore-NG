package com.humanfactor.emf.repository.it.transport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.humanfactor.emf.repository.api.quota.BranchQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.IdentityQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.MetamodelTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.OperationTypeQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.ProjectQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.RoleQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.TenantQuotaExceededException;
import com.humanfactor.emf.repository.api.quota.WindowedQuotaExceededException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.Credentials;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.SecuredRepositoryService;
import com.humanfactor.emf.repository.server.SessionScopedRepository;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.quota.InMemoryBranchQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryIdentityQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryMetamodelTypeQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryOperationTypeQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryProjectQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryRoleQuota;
import com.humanfactor.emf.repository.server.quota.InMemoryTenantQuota;
import com.humanfactor.emf.repository.server.quota.WindowedCommitQuota;
import com.humanfactor.emf.repository.server.resolver.AclRoleResolver;
import com.humanfactor.emf.repository.server.resolver.SingleTenantResolver;
import com.humanfactor.emf.repository.transport.EmbeddedServerPolicy;
import com.humanfactor.emf.repository.transport.hessian.client.VellumHessianClient;
import com.humanfactor.emf.repository.transport.hessian.server.JettyHessianServer;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

/**
 * All eight commit quotas bite on the Hessian port, and each one reports itself.
 *
 * <p>Eight dedicated suites cover these on the JSON transport and none covered them here. The quotas are
 * enforced in {@code SecuredRepositoryService}, which this port has fronted since it was guarded, so the
 * reasonable inference is that they already applied — and that is exactly the inference that turned out to be
 * false for the drain gate, which also looked like it lived below the transport and in fact lived in one port's
 * route table. A control whose reach is inferred rather than observed is the recurring shape in this codebase;
 * these are cheap to observe.
 *
 * <p>Each case asserts the <em>specific</em> exception rather than "a quota refused it". That is what
 * distinguishes "the branch ceiling bit" from "some ceiling bit", and it is the half a coarser assertion would
 * lose: every case here configures a tight budget of the kind under test <em>and</em> a generous one of another
 * kind, so naming the wrong exception would mean the wrong quota is being consulted. It also proves these
 * exception types survive the binary wire as themselves — a Hessian fault carrying an unlisted class would
 * arrive as something generic, and a client could not tell which limit it hit or whether waiting would help.
 */
class HessianQuotaEnforcementTest {

    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    private JettyHessianServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void anIdentityOverrunIsRefusedAndTheBudgetIsRestoredForTheNextCommit() {
        VellumHessianClient vellum = startWith(s -> s.withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);

        assertThrows(IdentityQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));

        // The control, and the reason a refusal is not just a broken port: a commit inside the budget lands, and
        // the refused one charged nothing — reservations are released when a commit does not stick.
        Version within = vellum.sync().commit("proj", Branch.DEFAULT, base, ops(3), LOG, null);
        assertNotNull(within.id());
        assertEquals(within.id(), vellum.sync().headOf("proj", Branch.DEFAULT));
    }

    @Test
    void aTenantOverrunReportsTheTenantCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withTenantQuota(InMemoryTenantQuota.ofMaxOperations(3), new SingleTenantResolver("acme")));
        VersionId base = share(vellum);

        assertThrows(TenantQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void aProjectOverrunReportsTheProjectCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withProjectQuota(InMemoryProjectQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);

        assertThrows(ProjectQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void aBranchOverrunReportsTheBranchCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withProjectQuota(InMemoryProjectQuota.ofMaxOperations(100))
                .withBranchQuota(InMemoryBranchQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);

        assertThrows(BranchQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void aRoleOverrunReportsTheRoleCeiling() {
        AclAuthorizationStrategy acl = new AclAuthorizationStrategy();
        VellumHessianClient vellum = startWith(acl, s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withRoleQuota(InMemoryRoleQuota.ofMaxOperations(3), new AclRoleResolver(acl)));
        VersionId base = share(vellum);

        assertThrows(RoleQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void aWindowOverrunReportsTheWindowedCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withWindowedQuota(WindowedCommitQuota.ofMaxOperationsPerWindow(3, 3_600_000)));
        VersionId base = share(vellum);

        assertThrows(WindowedQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void anOperationTypeOverrunReportsTheOperationTypeCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withOperationTypeQuota(InMemoryOperationTypeQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);

        assertThrows(OperationTypeQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, ops(4), LOG, null));
    }

    @Test
    void aMetamodelTypeOverrunReportsTheMetamodelTypeCeiling() {
        VellumHessianClient vellum = startWith(s -> s
                .withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(100))
                .withMetamodelTypeQuota(InMemoryMetamodelTypeQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);

        assertThrows(MetamodelTypeQuotaExceededException.class,
                () -> vellum.sync().commit("proj", Branch.DEFAULT, base, bookEdits(4), LOG, null));
    }

    /**
     * The merge commit on the management route funnels into the same guarded commit, so it is under the same
     * ceilings. A second route reaching the repository by a different method is exactly where an enforcement gap
     * hides, and this port now has three of them.
     */
    @Test
    void theManagementRoutesMergeCommitIsUnderTheSameCeiling() {
        VellumHessianClient vellum = startWith(s -> s.withIdentityQuota(InMemoryIdentityQuota.ofMaxOperations(3)));
        VersionId base = share(vellum);
        VersionId branchTip = vellum.projects().createBranch("proj", base, "feature").head();

        assertThrows(IdentityQuotaExceededException.class,
                () -> vellum.projects().commitMerge("proj", Branch.DEFAULT, base, branchTip, ops(4), LOG));
    }

    // ---- harness ---------------------------------------------------------------

    private VellumHessianClient startWith(Consumer<SecuredRepositoryService> quotas) {
        return startWith(new AclAuthorizationStrategy(), quotas);
    }

    /**
     * A guarded Hessian port over a service configured with {@code quotas}, and a client authenticated to it.
     * The ACL is passed in because the role quota resolves a caller's role through the same strategy the guard
     * authorises with — a second one would let the quota key off a role the guard never granted.
     */
    private VellumHessianClient startWith(AclAuthorizationStrategy acl,
                                          Consumer<SecuredRepositoryService> quotas) {
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured = new SecuredRepositoryService(
                new RepositoryService(new InMemoryPersistenceProvider()), sessions, acl);
        quotas.accept(secured);

        server = new JettyHessianServer(
                SessionScopedRepository.resolver(secured), EmbeddedServerPolicy.none(), 0).start();
        return new VellumHessianClient(URI.create("http://localhost:" + server.port()))
                .useSession(sessions.login(new Credentials("alice", "pw")).id().value());
    }

    /** Shares the fixture project over the wire under test, so even the setup exercises the port. */
    private static VersionId share(VellumHessianClient vellum) {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(BOOK, "Book"));
        return vellum.projects().share("proj", p, LOG, null, null, null).id();
    }

    /** {@code count} edits to one attribute — the shape the JSON quota suites commit. */
    private static ChangePackage ops(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(BOOK, "title", null, "v" + i));
        }
        return new ChangePackage(list, LOG);
    }

    /** {@code count} edits across distinct attributes — what the metamodel-type suite commits. */
    private static ChangePackage bookEdits(int count) {
        List<AbstractOperation> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(new AttributeOperation(BOOK, "f" + i, null, "v" + i));
        }
        return new ChangePackage(list, LOG);
    }
}
