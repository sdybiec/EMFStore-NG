package com.humanfactor.emf.repository.it;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /**
     * The downstream offline client-kit (ADR 0004, {@code repository-clientkit}) is an application layer <em>over</em>
     * the client SDK, not part of the core/client/server module cut these rules guard. Its {@code clientkit.server}
     * sub-package (local-server <em>control</em>) legitimately uses the client SDK, so a {@code ..server..} matcher
     * would false-positive {@link #theServerDoesNotDependOnTheClient}. Keep it out of the SDK-cut scan; its own
     * boundary is checked by {@link #theClientKitDependsOnTheClientTierNotTheServerTier}.
     */
    private static final ImportOption EXCLUDE_CLIENTKIT =
            location -> !location.contains("com/humanfactor/emf/repository/clientkit/");

    private static final JavaClasses PRODUCTION = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .withImportOption(EXCLUDE_CLIENTKIT)
            .importPackages("com.humanfactor.emf.repository");

    private static final JavaClasses CLIENTKIT = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.humanfactor.emf.repository.clientkit");

    private static final JavaClasses CLIENTKIT_EMF = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.humanfactor.emf.repository.clientkit.emf");

    /**
     * Every tier these rules are about is actually in the scan that gets checked.
     *
     * <p>The floor, and the reason it is here rather than assumed. Each rule below is a
     * {@code noClasses().that(X).should().dependOnClassesThat(Y)} over an importer, and <b>an
     * {@code ArchRule} whose {@code should()} target is absent from the scan passes trivially</b> — nothing can
     * depend on classes that were never imported. This is not the {@code allowEmptyShould} case ArchUnit has a
     * setting for: in {@link #nothingDependsOnTheHessianBindingExceptThroughTheSpi()} the {@code that()} set is
     * every class <em>outside</em> the Hessian packages, which is never empty. It is the target that vanishes,
     * and it vanishes silently.
     *
     * <p>That rule is the one that prompted this, because its own javadoc states the assumption in prose —
     * "this rule sees the binding because the integration-test module is the one place all modules share a
     * classpath" — and {@code repository-transport-hessian} is an <b>optional, {@code provided}-scoped</b>
     * module. Drop it from this module's dependencies, scope it away, or rename its packages, and the rule goes
     * on passing while checking nothing about Hessian at all. Ten rules rest on three importers, so the check
     * is written for all of them rather than for the one that raised it.
     *
     * <p>This repository has fixed the same shape three times already — {@code hessian-route-floor},
     * {@code hessian-parity-floor}, {@code hessian-root-floor} — each time for a scan that recovers its subject
     * from the tree. Those are all in {@code it.docs}; this one is the same rule applied to a bytecode scan,
     * which is where it was missing.
     */
    @Test
    void everyTierTheseRulesAreAboutIsInTheScanTheyAreCheckedAgainst() {
        List<String> empty = new ArrayList<>();
        // Every package identifier that appears in a that() or should() clause below, against the importer that
        // rule checks. A tier missing here is a rule that cannot fail.
        requireClasses(PRODUCTION, "PRODUCTION", empty,
                "..client..", "..server..", "..api..", "com.humanfactor.emf.repository.admin..",
                "..editsession..", "..editsession.server..", "..security..", "..security.server..",
                "..transport.hessian.client..", "..transport.hessian.server..",
                "com.humanfactor.emf.repository.client", "..client.workspace..");
        requireClasses(CLIENTKIT, "CLIENTKIT", empty, "..clientkit..");
        requireClasses(CLIENTKIT_EMF, "CLIENTKIT_EMF", empty, "..clientkit.emf..");

        assertTrue(empty.isEmpty(),
                empty.size() + " tier(s) named by a boundary rule are absent from the scan that rule runs "
                        + "against, so those rules pass without checking anything:\n  "
                        + String.join("\n  ", empty));
    }

    /**
     * The hazard the floor above guards, demonstrated rather than described.
     *
     * <p>It is easy to write "that rule would pass vacuously" in a comment and be wrong about it, so this runs
     * the experiment: import the same production classes with the Hessian binding held out, then check
     * {@link #nothingDependsOnTheHessianBindingExceptThroughTheSpi()}'s rule, verbatim, against that scan.
     * <b>It passes</b> — reaching the end of this method is the result. A rule saying "nothing may depend on
     * these packages" is satisfied for free when the packages are not there.
     *
     * <p>The first assertion is this case's own anti-vacuity control: if the exclusion excluded nothing, the
     * scan would still hold the binding and the rule would be passing for the ordinary reason instead of the
     * interesting one, and the demonstration would be of nothing.
     */
    @Test
    void theHessianRulePassesAgainstAScanThatHasNoHessianInIt() {
        JavaClasses withoutHessian = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .withImportOption(EXCLUDE_CLIENTKIT)
                .withImportOption(l -> !l.contains("com/humanfactor/emf/repository/transport/hessian/"))
                .importPackages("com.humanfactor.emf.repository");

        assertTrue(withoutHessian.stream().noneMatch(JavaClass.Predicates.resideInAPackage("..transport.hessian..")),
                "the exclusion held nothing out, so this case would demonstrate nothing");
        assertFalse(withoutHessian.isEmpty(), "...and the scan must still hold the rest of the tree");

        // The rule, verbatim. It does not throw. That is the whole finding.
        noClasses().that().resideOutsideOfPackage("..transport.hessian..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("..transport.hessian.client..", "..transport.hessian.server..")
                .check(withoutHessian);
    }

    /** Records any of {@code packages} that matches no class in {@code classes}. */
    private static void requireClasses(JavaClasses classes, String scan, List<String> empty, String... packages) {
        for (String pkg : packages) {
            DescribedPredicate<JavaClass> inPackage = JavaClass.Predicates.resideInAPackage(pkg);
            if (classes.stream().noneMatch(inPackage)) {
                empty.add(scan + " contains no class in \"" + pkg + "\"");
            }
        }
    }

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
     * ADR 0004's invariant for the offline client-kit: it is built over {@code repository-client} and must never
     * reach into the <em>server</em> tier — neither the service surface ({@code ...repository.server..}) nor the
     * transport server ({@code ...transport.http.server..}). Stated with full package prefixes rather than
     * {@code ..server..} so it targets the SDK server module precisely and does not catch the kit's own
     * {@code clientkit.server} (local-server control) sub-package. This is what keeps a thin non-RCP client from
     * dragging a server/Jetty stack in through the kit.
     */
    @Test
    void theClientKitDependsOnTheClientTierNotTheServerTier() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..clientkit..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.humanfactor.emf.repository.server..",
                        "com.humanfactor.emf.repository.transport.http.server..");
        rule.check(CLIENTKIT);
    }

    /**
     * ADR 0005's invariant for the opt-in client-kit EMF layer ({@code repository-clientkit-emf}, package
     * {@code clientkit.emf}): the extracted EMF mapping/recorders that non-RCP clients reuse must reach neither the
     * server tier ({@code ...repository.server..}, {@code ...transport.http.server..}) nor — the regression this
     * split exists to prevent — <em>back into the server-side EMF facade</em> that stayed behind in
     * {@code repository-emf} ({@code ...repository.emf..}: {@code StructuredEmfRepository}). If the mapper ever
     * imported {@code StructuredEmfRepository}, depending on the EMF layer would drag {@code repository-server} (and
     * its Jetty/EMF stack) back in, defeating the whole reuse cut. The general {@code ..clientkit..} rule above
     * already spans this package; this states the EMF-specific edge explicitly so the boundary is named where ADR
     * 0005 lives.
     */
    @Test
    void theClientKitEmfLayerDependsOnTheClientTierNotTheServerFacade() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..clientkit.emf..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.humanfactor.emf.repository.server..",
                        "com.humanfactor.emf.repository.transport.http.server..",
                        "com.humanfactor.emf.repository.emf..");
        rule.check(CLIENTKIT_EMF);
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

    /**
     * Layering / naming discipline (golden-paths design note §Option&nbsp;6): the {@code client.workspace} package is
     * the documented <em>front door</em> (WorkspaceSdk / WorkspaceProject / outcomes), and the SPI / power layer — the
     * exact {@code com.humanfactor.emf.repository.client} package holding {@code ProjectSpace},
     * {@code SynchronizationController}, and the change recorders — sits <em>below</em> it. The façade depends on the
     * power layer, never the reverse. This gives the naming teeth: were the SPI to reach up into the façade, the two
     * "layers" would be one tangled surface and the "which door" story a fiction. The exact-package matcher targets
     * the power layer without catching the façade sub-package (or the unrelated {@code transport.http.client}).
     */
    @Test
    void thePowerLayerDoesNotDependOnTheWorkspaceFacade() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("com.humanfactor.emf.repository.client")
                .should().dependOnClassesThat().resideInAPackage("..client.workspace..");
        rule.check(PRODUCTION);
    }
}
