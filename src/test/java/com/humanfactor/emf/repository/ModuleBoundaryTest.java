package com.humanfactor.emf.repository;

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
     * <p>This holds with no exceptions: the admin/DTO slice relocated the server-owned DTOs the transport clients
     * reconstruct — {@code QuotaUsage} to {@code api.quota}, and {@code IntegrityReport}/{@code IntegrityProblem}
     * (once nested in {@code server.codec.IntegrityVerifier}) to {@code api.backup} — so {@code AdminHttpClient}
     * no longer imports any {@code server} package. ({@code AdminHttpClient} still reconstructs the {@code admin.*}
     * status/job DTOs — server-side, but in the {@code admin} package rather than under {@code ..server..}, so this
     * rule does not catch them. Relocating those to {@code api.admin} is the remaining step of the admin/DTO slice,
     * after which a {@code client ⇏ admin} rule closes that edge too.)
     */
    @Test
    void theClientDoesNotDependOnTheServer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..client..")
                .should().dependOnClassesThat().resideInAPackage("..server..");
        rule.check(PRODUCTION);
    }

    /**
     * The extracted contract package stays neutral — it is the shared vocabulary a future {@code repository-core}
     * owns, so it may depend on neither the client nor the server. This locks the extraction #1 relocation in
     * place.
     */
    @Test
    void theApiContractDependsOnNeitherClientNorServer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..api..")
                .should().dependOnClassesThat().resideInAnyPackage("..client..", "..server..");
        rule.check(PRODUCTION);
    }

    /**
     * The server must not reach back into the client — the reverse edge that would create a module cycle
     * (the risk ADR 0001 flags for {@code editsession}). Since extraction #2, {@code ..server..} also spans the
     * transport servers ({@code transport.http.server.*}); none of them reach into any {@code ..client..} package.
     * It holds today; this keeps it that way.
     */
    @Test
    void theServerDoesNotDependOnTheClient() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..server..")
                .should().dependOnClassesThat().resideInAPackage("..client..");
        rule.check(PRODUCTION);
    }
}
