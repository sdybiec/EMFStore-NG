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
     * The client SDK must not reach into the server — the edge that would make {@code repository-client}
     * unbuildable without {@code repository-server}. One tracked residual remains (ADR 0001): the embedded /
     * test wiring {@code ServerConnection.inProcess(RepositoryService)} still binds to the concrete service; the
     * ADR defers relocating that into {@code cli/}. That one class is excluded here so the rule guards everything
     * else and names precisely what is left to remove — when the residual is gone, drop the exclusion.
     */
    @Test
    void theClientDoesNotDependOnTheServer() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..client..")
                // Exclude ServerConnection AND its nested classes (the anonymous in-process endpoint the
                // inProcess(RepositoryService) factory returns lives in ServerConnection$1).
                .and().haveNameNotMatching(
                        "com\\.humanfactor\\.emf\\.repository\\.client\\.workspace\\.ServerConnection(\\$.*)?")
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
     * (the risk ADR 0001 flags for {@code editsession}). It holds today; this keeps it that way.
     */
    @Test
    void theServerDoesNotDependOnTheClient() {
        ArchRule rule = noClasses()
                .that().resideInAPackage("..server..")
                .should().dependOnClassesThat().resideInAPackage("..client..");
        rule.check(PRODUCTION);
    }
}
