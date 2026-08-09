package com.humanfactor.emf.repository.it;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;

import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Guards the client / server / contract module boundaries that <b>ADR 0001</b> will turn into a Maven reactor
 * cut. The whole bet of the offline-client work (and of ADR 0001, extraction #1) is that these invariants
 * already hold inside the single module, so the future split is mechanical rather than a redesign. This test
 * fails the build the moment a new import erodes one of them — the split-ready discipline, enforced instead of
 * merely documented.
 *
 * <p>Scope: production classes only (tests deliberately drive client + server together in-process and would
 * violate every rule).
 */
class ModuleBoundaryTest {

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.humanfactor.emf.repository");

    /**
     * The client tier must not reach into the server — the edge that would make {@code repository-client}
     * unbuildable without {@code repository-server}. The {@code ..client..} match spans both the client SDK
     * ({@code client.*}) and, since extraction #2 split the transport package, the JSON transport client stubs
     * ({@code transport.http.client.*}).
     *
     * <p>This holds with no exceptions: the admin/DTO slice relocated every server-owned DTO the transport
     * clients reconstruct — {@code QuotaUsage} → {@code api.quota}, {@code IntegrityReport}/{@code IntegrityProblem}
     * → {@code api.backup}, and the admin status/job DTOs → {@code api.admin} (see
     * {@link #theClientDoesNotDependOnAdminServices}) — so the whole client tier imports only the neutral
     * {@code api} contract and the wire core.
     */
    @Test
    void theClientDoesNotDependOnTheServer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..client..")
                .should().dependOnClassesThat().resideInAPackage("..server..");
        rule.check(PRODUCTION);
    }

    /**
     * The client tier must not reach into the admin <em>services</em> either — those go to
     * {@code repository-server}, while the admin <em>DTOs</em> a client reconstructs now live in {@code api.admin}.
     * Matched by the full package prefix {@code com.humanfactor.emf.repository.admin..} so it guards the services
     * tree without catching the neutral {@code api.admin} DTOs. The admin/DTO slice made this hold with no
     * exceptions ({@code AdminHttpClient} was the last client to import {@code admin.*}).
     */
    @Test
    void theClientDoesNotDependOnAdminServices() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..client..")
                .should().dependOnClassesThat().resideInAPackage("com.humanfactor.emf.repository.admin..");
        rule.check(PRODUCTION);
    }

    /**
     * The extracted contract package stays neutral — it is the shared vocabulary a future {@code repository-core}
     * owns, so it may depend on neither the client nor the server. This locks the extraction #1 relocation in
     * place. Since extraction #5 relocated the shared admin DTOs here ({@code api.admin}: {@code Job},
     * {@code TenantStatus}, {@code NodeReadiness}/{@code NodeState}, {@code ProbeResult}, {@code AdminNotConfiguredException},
     * …), the forbidden set also spans the admin <em>services</em> tree ({@code com.humanfactor.emf.repository.admin..},
     * which is server-tier and matched by full prefix so it does not catch these {@code api.admin} DTOs): a DTO
     * regressing into a live admin service — a {@code JobStore}, a {@code NodeHealth} — would be the back-edge
     * that strands {@code api.admin} on {@code repository-server}.
     */
    @Test
    void theApiContractDependsOnNeitherClientNorServer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..api..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..client..", "..server..", "com.humanfactor.emf.repository.admin..");
        rule.check(PRODUCTION);
    }

    /**
     * The server must not reach back into the client — the reverse edge that would create a module cycle. ADR
     * 0001 flagged {@code editsession} as the standing risk here: its host <em>constructs and drives</em> the
     * client SDK ({@code ProjectSpace}/{@code ApiChangeRecorder}). Extraction #3 resolved it by lifting the
     * surface the host needs into the neutral vocabulary ({@code editsession.SessionEditor}/
     * {@code EditSessionSpace}) behind an {@code EditSessionSdkFactory} seam, so {@code ..server..} now also
     * spans {@code editsession.server.*} (host + session + view protocol) — and, since extraction #4, the
     * infrastructure security impls ({@code security.server.*}: {@code Jdbc*}/{@code Ldap*}/{@code Jndi*}) — and,
     * like the transport servers ({@code transport.http.server.*}), none of them reach into any {@code ..client..}
     * package. It holds today; this keeps it that way.
     */
    @Test
    void theServerDoesNotDependOnTheClient() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..server..")
                .should().dependOnClassesThat().resideInAPackage("..client..");
        rule.check(PRODUCTION);
    }

    /**
     * The {@code editsession} view protocol is shared vocabulary a future {@code repository-core} owns — the wire
     * commands/events/snapshot ({@code ViewCommand}, {@code SessionEvent}, {@code ViewSnapshot}) both transport
     * tiers speak, plus the lifted SDK-surface interfaces ({@code SessionEditor}, {@code EditSessionSpace},
     * {@code EditSessionSdkFactory}) the host binds to. Only its {@code editsession.server} sub-package (host,
     * session, view protocol) is server-tier; the neutral remainder must depend on neither the client nor the
     * server, exactly like {@code api}. This is what makes the host's move to {@code repository-server} above a
     * clean cut rather than a cycle.
     */
    @Test
    void theEditSessionViewProtocolStaysNeutral() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..editsession..")
                .and().resideOutsideOfPackage("..editsession.server..")
                .should().dependOnClassesThat().resideInAnyPackage("..client..", "..server..");
        rule.check(PRODUCTION);
    }

    /**
     * The {@code security} contract is shared vocabulary a future {@code repository-core} owns: the value types
     * the client reconstructs ({@code SessionId}, {@code Credentials}, {@code Role}, {@code AccessDeniedException},
     * {@code AuthenticationException}), the strategy/store interfaces ({@code AuthenticationStrategy},
     * {@code AuthorizationStrategy}, {@code AclStore}, {@code SessionStore}, {@code DirectoryBinder}), and their
     * in-memory defaults. Extraction #4 moved only the infrastructure-backed impls — {@code Jdbc*} (JDBC),
     * {@code Ldap*}/{@code Jndi*} (directory) — into {@code security.server}, the server-tier slice; the neutral
     * remainder must depend on neither the client nor the server, so the value types stay reachable from the
     * client tier ({@link #theClientDoesNotDependOnTheServer}) once the reactor splits the module.
     */
    @Test
    void theSecurityContractStaysNeutral() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..security..")
                .and().resideOutsideOfPackage("..security.server..")
                .should().dependOnClassesThat().resideInAnyPackage("..client..", "..server..");
        rule.check(PRODUCTION);
    }

    /**
     * The Hessian binary-RPC binding is an <em>optional</em> module ({@code repository-transport-hessian}): the
     * core, client, and server tiers reach it only through the transport SPIs ({@code RemoteEndpointProvider},
     * {@code EmbeddedServerProvider}), never by a direct reference. Nothing outside the {@code transport.hessian}
     * binding may depend on its client/server bindings — that edge would drag Hessian (and its Caucho/Jetty
     * dependencies) back into a tier that is meant to build without it, and would cycle the module the SPI seam
     * exists to keep acyclic. This rule sees the binding because the integration-test module is the one place all
     * modules — including {@code repository-transport-hessian} — share a classpath.
     */
    @Test
    void nothingDependsOnTheHessianBindingExceptThroughTheSpi() {
        ArchRule rule = noClasses()
                .that().resideOutsideOfPackage("..transport.hessian..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("..transport.hessian.client..", "..transport.hessian.server..");
        rule.check(PRODUCTION);
    }
}
