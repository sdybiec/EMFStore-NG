package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.PersistenceProvider;
import com.humanfactor.emf.repository.server.persistence.StoreBackup;
import com.humanfactor.emf.repository.server.codec.BinaryVersionCodec;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Demonstrates the read-replica topology (production-readiness PROD-15). Because the read path
 * ({@code resolve} / checkout / history / getChanges) is <b>lock-free</b> over an append-only store, it scales
 * horizontally: a <b>write</b> service commits to the primary (where the coordinator serializes writes), and
 * separate <b>read-only</b> services serve checkouts from replicas that trail the primary by the datastore's
 * replication lag.
 *
 * <p>The split is at the <i>service</i> level, not the storage seam — the commit path itself does strongly
 * consistent reads (it must read the current head from the primary), so only client read traffic fans out to
 * replicas. Replication is simulated with {@link StoreBackup} (primary → replica), the append-only "copy a
 * log" model.
 */
class ReadReplicaRoutingTest {

    private final ModelElementId book = ModelElementId.fromString("book");
    private final LogMessage log = new LogMessage("alice", Instant.EPOCH, "seed");

    private InMemoryProject bookProject() {
        InMemoryProject p = new InMemoryProject();
        p.addElement(ModelElement.create(book, "Book"));
        return p;
    }

    private void replicate(PersistenceProvider primary, PersistenceProvider freshReplica) {
        StoreBackup backup = new StoreBackup(new BinaryVersionCodec());
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        backup.backup(primary, buf);
        backup.restore(new ByteArrayInputStream(buf.toByteArray()), freshReplica);
    }

    @Test
    void writesHitThePrimaryReadsAreServedFromaReplica() {
        InMemoryPersistenceProvider primary = new InMemoryPersistenceProvider();
        InMemoryPersistenceProvider replica = new InMemoryPersistenceProvider();

        // The write service commits to the primary (strongly consistent — the commit reads the head here).
        RepositoryService writeService = new RepositoryService(primary);
        VersionId base = writeService.share("lib", bookProject(), log).id();
        writeService.commit("lib", Branch.DEFAULT, base,
                new ChangePackage(List.of(new AttributeOperation(book, "title", null, "EMF")), log), log);

        // A read-only service over the replica trails until replication.
        RepositoryService readService = new RepositoryService(replica);
        assertFalse(replica.hasProject("lib"), "replica trails the primary until replication");

        // Replicate the append-only log, then the read service serves checkouts/history from the replica.
        replicate(primary, replica);
        assertEquals("EMF", readService.checkout("lib", Branch.DEFAULT).project().element(book).getAttribute("title"));
        assertEquals(2, readService.getHistory("lib", Branch.DEFAULT).size());
    }
}
