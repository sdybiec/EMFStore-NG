package com.humanfactor.emf.repository.admin;

import com.humanfactor.emf.repository.admin.retention.KeepAllRetentionPolicy;
import com.humanfactor.emf.repository.admin.retention.MaxHistoryLengthRetentionPolicy;
import com.humanfactor.emf.repository.admin.retention.MaxVersionsQuotaPolicy;
import com.humanfactor.emf.repository.admin.retention.QuotaExceededException;
import com.humanfactor.emf.repository.admin.retention.QuotaPolicy;
import com.humanfactor.emf.repository.admin.retention.UnlimitedQuotaPolicy;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.VersioningEngine;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PoliciesTest {

    private final ModelElementId e = ModelElementId.fromString("e");
    private final LogMessage log = new LogMessage("scott", Instant.EPOCH, "m");

    private List<Version> buildHistory(int commits) {
        VersioningEngine engine = new VersioningEngine(new InMemoryPersistenceProvider());
        InMemoryProject initial = new InMemoryProject();
        initial.addElement(ModelElement.create(e, "E"));
        engine.share("p", initial, log);
        Object prev = null;
        for (int i = 1; i <= commits; i++) {
            String v = "v" + i;
            engine.commit("p", new ChangePackage(
                    List.of(new AttributeOperation(e, "a", prev, v)), log), log);
            prev = v;
        }
        return engine.history("p", Branch.DEFAULT);
    }

    @Test
    void keepAllPrunesNothing() {
        assertTrue(new KeepAllRetentionPolicy().selectForPruning(buildHistory(5)).isEmpty());
    }

    @Test
    void maxHistoryLengthPrunesOldInteriorVersions() {
        List<Version> history = buildHistory(5); // v0..v5 (6 versions)
        List<VersionId> prune = new MaxHistoryLengthRetentionPolicy(3).selectForPruning(history);
        // keep newest 3 (v3,v4,v5); root v0 retained; prune interior v1,v2
        assertEquals(List.of(VersionId.of("v1"), VersionId.of("v2")), prune);
    }

    @Test
    void maxVersionsQuotaBlocksBeyondLimit() {
        QuotaPolicy quota = new MaxVersionsQuotaPolicy(3);
        assertDoesNotThrow(() -> quota.checkWithinQuota(2, 1));
        assertThrows(QuotaExceededException.class, () -> quota.checkWithinQuota(3, 1));
    }

    @Test
    void unlimitedQuotaNeverBlocks() {
        assertDoesNotThrow(() -> new UnlimitedQuotaPolicy().checkWithinQuota(1_000_000, 1_000));
    }
}
