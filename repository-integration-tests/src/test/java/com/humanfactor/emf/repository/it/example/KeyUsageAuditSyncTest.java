package com.humanfactor.emf.repository.it.example;

import com.humanfactor.emf.repository.api.admin.AuditEvent;
import com.humanfactor.emf.repository.admin.audit.InMemoryAuditLog;
import com.humanfactor.emf.repository.admin.audit.JsonLinesAuditSink;
import com.humanfactor.emf.repository.admin.audit.ShippingAuditLog;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.crypto.AuditingTenantKeyring;
import com.humanfactor.emf.repository.crypto.CipherException;
import com.humanfactor.emf.repository.crypto.InMemoryKeyUsageLog;
import com.humanfactor.emf.repository.crypto.InMemoryTenantKeyring;
import com.humanfactor.emf.repository.crypto.KeyUsageEvent;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.server.codec.EncryptingVersionCodec;
import com.humanfactor.emf.repository.server.persistence.JdbcPersistenceProvider;
import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;

import org.h2.jdbcx.JdbcDataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.StringWriter;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The tutorial's key-usage audit story (spec §14.5, §13.5): every use of a tenant's data key — each seal
 * on write, each open on read, and crucially each <em>refused</em> open — is written to an append-only
 * trail. An {@link AuditingTenantKeyring} decorates any keyring, so the audit rides transparently under
 * the {@code EncryptingVersionCodec} seam. The trail is queryable in memory ({@link InMemoryKeyUsageLog})
 * and can be forwarded into the server's existing audit-log-shipping pipeline, so key usage lands in the
 * same NDJSON SIEM feed as privileged administrative actions.
 *
 * <p>Runs in-process over H2, on the encryption-at-rest datastore setup, with a fixed clock so the
 * recorded timestamps are deterministic.
 */
class KeyUsageAuditSyncTest {

    private static final AtomicInteger DB = new AtomicInteger();
    private final ModelElementId book = ModelElementId.fromString("b0");
    private final LogMessage log = new LogMessage("alice", Instant.ofEpochSecond(1_700), "edit");
    private static final Clock CLOCK = Clock.fixed(Instant.ofEpochSecond(1_700), ZoneOffset.UTC);

    /** projectId → tenant: the part before the first '-' ("penguin-library" → "penguin"). */
    private static final Function<String, String> TENANT_OF =
            projectId -> projectId.substring(0, projectId.indexOf('-'));

    private JdbcDataSource ds;

    @BeforeEach
    void encryptedDatastore() {
        ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:gutenberg-keyaudit-" + DB.incrementAndGet() + ";DB_CLOSE_DELAY=-1");
    }

    private RepositoryService serviceOver(AuditingTenantKeyring ring) {
        return new RepositoryService(
                new JdbcPersistenceProvider(ds).withCodec(new EncryptingVersionCodec(ring, TENANT_OF)));
    }

    @Test
    void everySealAndOpenOfATenantsKeyIsRecorded() {
        InMemoryKeyUsageLog usage = new InMemoryKeyUsageLog();
        AuditingTenantKeyring keyring = new AuditingTenantKeyring(
                new InMemoryTenantKeyring().withTenant("penguin"), usage, CLOCK);
        RepositoryService service = serviceOver(keyring);

        Version v0 = service.share("penguin-library", library(), log);  // seal (write the root)
        service.commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("annotated"), log); // seal
        service.checkout("penguin-library");                            // open (read the head)

        List<KeyUsageEvent> events = usage.eventsFor("penguin");
        assertTrue(events.stream().anyMatch(e -> e.operation().equals("seal")), "expected seal events");
        assertTrue(events.stream().anyMatch(e -> e.operation().equals("open")), "expected open events");
        // Every use succeeded, was attributed to Penguin's key, and stamped with the audit clock.
        assertTrue(events.stream().allMatch(e -> e.outcome().equals("ok")));
        assertTrue(events.stream().allMatch(e -> e.timestamp() == 1_700_000L));
    }

    @Test
    void aRefusedKeyUseIsAudited() {
        // Penguin's data is sealed under keyring A.
        serviceOver(new AuditingTenantKeyring(
                new InMemoryTenantKeyring().withTenant("penguin"), new InMemoryKeyUsageLog(), CLOCK))
                .share("penguin-library", library(), log);

        // Keyring B holds a DIFFERENT penguin key; reading the same datastore fails to open — and the
        // refused key use is recorded before the exception propagates (the signal a SIEM alerts on).
        InMemoryKeyUsageLog usageB = new InMemoryKeyUsageLog();
        RepositoryService withWrongKey = serviceOver(new AuditingTenantKeyring(
                new InMemoryTenantKeyring().withTenant("penguin"), usageB, CLOCK));
        assertThrows(CipherException.class, () -> withWrongKey.checkout("penguin-library"));

        assertTrue(usageB.eventsFor("penguin").stream().anyMatch(e -> e.operation().equals("open") && e.denied()),
                "a denied open should be audited");
    }

    @Test
    void usageIsAttributedPerTenant() {
        InMemoryKeyUsageLog usage = new InMemoryKeyUsageLog();
        AuditingTenantKeyring keyring = new AuditingTenantKeyring(
                new InMemoryTenantKeyring().withTenant("penguin").withTenant("harper"), usage, CLOCK);
        RepositoryService service = serviceOver(keyring);

        Version p0 = service.share("penguin-library", library(), log);
        Version h0 = service.share("harper-library", library(), log);
        service.commit("penguin-library", Branch.DEFAULT, p0.id(), retitle("penguin edit"), log);
        service.commit("harper-library", Branch.DEFAULT, h0.id(), retitle("harper edit"), log);

        // Each tenant's key has its own trail, and the two together are the whole log.
        assertFalse(usage.eventsFor("penguin").isEmpty());
        assertFalse(usage.eventsFor("harper").isEmpty());
        assertTrue(usage.eventsFor("penguin").stream().allMatch(e -> e.tenant().equals("penguin")));
        assertTrue(usage.eventsFor("harper").stream().allMatch(e -> e.tenant().equals("harper")));
        assertEquals(usage.events().size(),
                usage.eventsFor("penguin").size() + usage.eventsFor("harper").size());
    }

    @Test
    void keyUsageShipsIntoTheServerAuditPipelineAsNdjson() {
        // Forward each key-use event into the server's existing audit-log-shipping pipeline: it is retained
        // locally AND shipped as one NDJSON line to a SIEM sink — the same trail privileged actions use.
        StringWriter siem = new StringWriter();
        ShippingAuditLog auditLog = new ShippingAuditLog(new InMemoryAuditLog(), new JsonLinesAuditSink(siem));
        AuditingTenantKeyring keyring = new AuditingTenantKeyring(
                new InMemoryTenantKeyring().withTenant("penguin"),
                event -> auditLog.record(new AuditEvent(
                        event.tenant(), event.timestamp(), "key." + event.operation(),
                        event.tenant() + "-key", event.outcome())),
                CLOCK);

        Version v0 = serviceOver(keyring).share("penguin-library", library(), log);
        serviceOver(keyring).commit("penguin-library", Branch.DEFAULT, v0.id(), retitle("annotated"), log);

        // The local copy retained every key use, and each was shipped as an NDJSON line naming the operation.
        assertFalse(auditLog.events().isEmpty());
        assertTrue(auditLog.events().stream().allMatch(e -> e.action().startsWith("key.")));
        String shipped = siem.toString();
        assertTrue(shipped.contains("\"action\":\"key.seal\""), shipped);
        assertEquals(auditLog.events().size(), shipped.strip().split("\n").length);
    }

    // ---- helpers ---------------------------------------------------------------

    private InMemoryProject library() {
        InMemoryProject project = new InMemoryProject();
        ModelElement b0 = ModelElement.create(book, "Book");
        b0.setAttribute("title", "Grimms' Fairy Tales");
        project.addElement(b0);
        return project;
    }

    private ChangePackage retitle(String title) {
        return new ChangePackage(List.of(new AttributeOperation(book, "title", null, title)), log);
    }
}
