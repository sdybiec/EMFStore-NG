package com.humanfactor.emf.repository;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the supply-chain configuration against silent removal (production-readiness PROD-17): the CI workflow
 * must carry the three assurance stages (SBOM, vuln-scan gate, sign/attest) and the POM must keep the CI-only
 * SBOM profile — while the offline default build stays free of those plugins.
 */
class SupplyChainConfigTest {

    @Test
    void ciWorkflowDeclaresSbomScanAndSign() throws Exception {
        String wf = Files.readString(TestRepoRoot.get().resolve(".github/workflows/supply-chain.yml"));
        assertTrue(wf.contains("cyclonedx:makeAggregateBom"), "workflow must generate an SBOM");
        assertTrue(wf.contains("trivy") || wf.contains("Trivy"), "workflow must run a vulnerability scan");
        assertTrue(wf.contains("exit-code: \"1\""), "the vuln scan must GATE the build (fail on findings)");
        assertTrue(wf.contains("cosign sign") && wf.contains("cosign attest"),
                "workflow must sign artifacts and attach the SBOM attestation");
    }

    @Test
    void pomHasTheCiOnlySbomProfileButNotInTheDefaultBuild() throws Exception {
        String pom = Files.readString(TestRepoRoot.get().resolve("pom.xml"));
        assertTrue(pom.contains("<id>ci</id>"), "POM must declare the CI profile");
        assertTrue(pom.contains("cyclonedx-maven-plugin"), "CI profile must build the SBOM");

        // The SBOM plugin must live INSIDE the ci profile, so the offline default build never resolves it.
        int profileStart = pom.indexOf("<profiles>");
        assertTrue(profileStart > 0);
        assertTrue(pom.indexOf("cyclonedx-maven-plugin") > profileStart,
                "the SBOM plugin must be inside the CI profile, not the default build");
    }
}
