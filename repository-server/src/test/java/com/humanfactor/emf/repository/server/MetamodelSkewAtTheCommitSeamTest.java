package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;
import com.humanfactor.emf.repository.observability.PerformanceMetrics;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.protocol.CommitToken;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * The <b>vintage</b> half of §14.1's trust boundary: a client may declare the metamodel it was generated from,
 * and a commit declaring one the project is not under is refused.
 *
 * <h2>What the structural boundary could not see</h2>
 * {@code CommitValidator} refuses a change package that does not fit the base state — an id out of bounds, a use
 * before its create, an introduced edge to an id that will not exist. All three are about <em>this</em> package
 * against <em>this</em> state, and a client generated from last release's {@code .ecore} passes every one of
 * them: its operations are perfectly well-formed, they just name features and types the project's metamodel does
 * not have. Nothing on the server read the metamodel, so nothing noticed. The library took the writes.
 *
 * <p>So the check added here is a string comparison and nothing more: the declaration against the id the project
 * recorded when it was shared. It is deliberately not conformance — enforcing the metamodel's <em>content</em>
 * means resolving the base and walking the resulting state per commit, which
 * {@code docs/design/scoping-an-ecore-conformance-validator.md} measured at 31 resolves and 4.5&times; the
 * garbage of an ungoverned commit, and decided against for this product.
 *
 * <h2>Why both skips are tested as hard as the refusal</h2>
 * A guard that refuses what it should but also refuses what it should not is worse than no guard: every client
 * written before {@code commitDeclaring} existed declares nothing, and every project shared without a metamodel
 * id has no vintage to disagree with. Both must pass through untouched, which is what makes this additive — and
 * the second skip is every library Sonoteca creates today, so if it were wrong the product would stop committing
 * entirely.
 */
class MetamodelSkewAtTheCommitSeamTest {

    private static final String PROJECT = "library";
    private static final String MINE = "http://example.org/library/2.0.0";
    private static final String THEIRS = "http://example.org/library/1.1.0";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("scott", Instant.ofEpochSecond(1), "edit");

    private static Project seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        p.addElement(book);
        return p;
    }

    private static ChangePackage retitle(String to) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", "orig", to)), LOG);
    }

    private static RepositoryService service() {
        return new RepositoryService(new InMemoryPersistenceProvider());
    }

    @Nested
    class When_the_project_records_a_metamodel {

        @Test
        void a_client_declaring_the_same_one_commits() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            Version v1 = svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott",
                    null, MINE);

            assertEquals(v1.id(), svc.headOf(PROJECT, Branch.DEFAULT), "the matching declaration advanced the head");
        }

        @Test
        void a_client_declaring_a_different_one_is_refused_and_nothing_is_appended() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                            null, THEIRS));

            assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
            assertTrue(refused.isMetamodelSkew());
            assertFalse(refused.isStaleBase(), "a skewed client must not be told to update: no update can fix it");
            assertFalse(refused.isLocked(), "nor to wait");
            assertEquals(v0.id(), svc.headOf(PROJECT, Branch.DEFAULT), "the refused commit left the head untouched");
        }

        /**
         * The message is the only thing a human reading a log or a dialog has, and "which of us is older" is the
         * first question they will ask — so both ids are in it, and the remedy is too.
         */
        @Test
        void the_refusal_names_both_ids_and_says_retrying_will_not_help() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                            null, THEIRS));

            assertTrue(refused.getMessage().contains(THEIRS), "the message does not say what the client declared");
            assertTrue(refused.getMessage().contains(MINE), "the message does not say what the project is under");
            assertTrue(refused.getMessage().contains(PROJECT), "the message does not say which project");
            assertTrue(refused.getMessage().contains("Retrying will not help"),
                    "the message does not say the one thing that distinguishes this from the other two refusals");
        }

        /**
         * Compared with {@code equals}, not normalised, and that is a decision rather than an omission. A
         * metamodel id is an opaque token the embedder chose (ADR 0008 Option B); for an EMF model it is
         * conventionally an nsURI, where case matters and {@code .../2.0.0} and {@code .../2.0.0/} are different
         * URIs. Inventing an equivalence here would be the server deciding which near-misses are the same
         * metamodel, which is exactly the judgement it has no basis to make.
         */
        @Test
        void a_near_miss_is_a_miss() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            for (String nearMiss : List.of(MINE + "/", MINE.toUpperCase(), " " + MINE, MINE + "\n")) {
                CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                        () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                                null, nearMiss),
                        "'" + nearMiss + "' was accepted as the project's metamodel id");
                assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
            }
        }

        /**
         * Counted, not just logged: one such rejection is a misconfigured client, a rising rate is a rollout.
         * The counter is exported as {@code vellum_commit_metamodel_skew_rejections_total}, which
         * {@code PerformanceMetricsTest} pins — a counter no scrape can read is not an operator signal.
         */
        @Test
        void the_rejection_is_counted_for_an_operator() {
            PerformanceMetrics metrics = new PerformanceMetrics();
            RepositoryService svc = service().withMetrics(metrics);
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);
            assertEquals(0, metrics.metamodelSkewRejections());

            assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                            null, THEIRS));

            assertEquals(1, metrics.metamodelSkewRejections());
            assertEquals(0, metrics.staleBaseRejections(), "a skewed commit is not an optimistic-contention event");
            assertEquals(0, metrics.lockedCommitRejections());
        }
    }

    @Nested
    class What_is_not_checked {

        /**
         * Every client written before {@code commitDeclaring} existed declares nothing, and the whole point of
         * the null contract is that those clients are untouched. If this failed, adding the check would have
         * stopped every existing client from committing.
         */
        @Test
        void a_client_that_declares_nothing_commits_even_against_a_recorded_metamodel() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            Version v1 = svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott",
                    null, null);

            assertEquals(v1.id(), svc.headOf(PROJECT, Branch.DEFAULT));
        }

        /**
         * And the other skip: a project shared without a metamodel id has nothing to disagree with. This is
         * every library Sonoteca creates — all of its {@code share} calls use the three-argument overload — so
         * the check is inert there until the embedder records one.
         */
        @Test
        void a_project_with_no_recorded_metamodel_accepts_any_declaration() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG); // no metamodel id
            assertTrue(svc.metamodel(PROJECT).isEmpty(), "the fixture recorded one, so this proves nothing");

            Version v1 = svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott",
                    null, THEIRS);

            assertEquals(v1.id(), svc.headOf(PROJECT, Branch.DEFAULT));
        }

        /** The plain commit is not a declaring one, so it is not checked — the overload is the opt-in. */
        @Test
        void the_plain_commit_is_unchanged() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);

            Version v1 = svc.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott");

            assertEquals(v1.id(), svc.headOf(PROJECT, Branch.DEFAULT));
        }
    }

    @Nested
    class Where_the_check_sits_in_the_commit_path {

        /**
         * <b>Skew beats a stale base.</b> Both refusals are a {@code CommitRejectedException} and a client reads
         * the reason to decide what to do, so the order decides which advice it gets. A stale base says "update
         * and retry"; a skew says "do not retry". A skewed client told to update would merge, retry, be refused
         * again, and loop — so the refusal that ends the loop has to win.
         */
        @Test
        void a_skewed_declaration_is_refused_before_the_stale_base_is_noticed() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);
            svc.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("moved on"), LOG, "someone else");

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                            null, THEIRS)); // stale base AND skewed

            assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason(),
                    "a skewed client was told to update, which will refuse it again for the same reason, forever");
        }

        /** The same ordering against the other retryable refusal: waiting cannot fix a wrong build either. */
        @Test
        void a_skewed_declaration_is_refused_before_another_client_s_lock() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);
            svc.acquireLock(PROJECT, "someone else");

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("no"), LOG, "scott",
                            null, THEIRS));

            assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
        }

        /**
         * A <b>merge</b> commit is checked by the same line, because every commit overload funnels through one
         * body. A second entry point for merging would have been a second place to forget this, which is the
         * argument {@code RepositoryService.commit} already makes about the other four guarantees.
         */
        @Test
        void a_merge_commit_is_checked_too() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);
            Branch side = svc.createBranch(PROJECT, v0.id(), "side");
            Version onSide = svc.commit(PROJECT, side.name(), v0.id(), retitle("side"), LOG, "scott");

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commit(PROJECT, Branch.DEFAULT, v0.id(), retitle("merged"), LOG, "scott",
                            null, onSide.id(), THEIRS));

            assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
            assertEquals(v0.id(), svc.headOf(PROJECT, Branch.DEFAULT), "the refused merge left the head untouched");
        }

        /**
         * <b>And it beats the idempotency token, which is a consequence worth stating.</b> The check runs before
         * the token lookup, so a retry presenting a token that already committed is refused rather than handed
         * the version it landed. That is the right way round: a declaration that does not match means this build
         * is not the one that may write here, and replying "already done, here it is" would hand a skewed client
         * a version it should not have been able to produce. The cost is narrow — the first attempt's declaration
         * must have differed, which means the build changed between the two tries.
         */
        @Test
        void a_retry_from_a_skewed_client_is_refused_rather_than_deduplicated() {
            RepositoryService svc = service();
            Version v0 = svc.share(PROJECT, seed(), LOG, MINE);
            CommitToken token = new CommitToken("retry-me");
            Version landed = svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott",
                    token, MINE);

            CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                    () -> svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG, "scott",
                            token, THEIRS));

            assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
            assertEquals(landed.id(), svc.headOf(PROJECT, Branch.DEFAULT), "and the landed commit is still the head");
            // The same token from a client that still declares the project's metamodel is deduplicated as ever.
            assertEquals(landed.id(), svc.commitDeclaring(PROJECT, Branch.DEFAULT, v0.id(), retitle("ok"), LOG,
                    "scott", token, MINE).id());
        }
    }

    @Nested
    class What_an_endpoint_that_cannot_check_does {

        /**
         * The default on {@code RepositoryEndpoint} <b>throws</b> when a declaration is made, rather than
         * quietly committing without it. That is the lesson of the idempotency token, which was a {@code default}
         * an RPC stub inherited: the call resolved locally, the token was dropped on the client's own stack, and
         * exactly-once became at-least-once with nothing failing anywhere to say so. A declaration dropped the
         * same way is worse than one never made, because the client believes it is protected.
         */
        @Test
        void it_declines_the_call_instead_of_dropping_the_declaration() {
            RepositoryEndpointWithoutTheCheck endpoint = new RepositoryEndpointWithoutTheCheck();

            UnsupportedOperationException declined = assertThrows(UnsupportedOperationException.class,
                    () -> endpoint.commitDeclaring(PROJECT, Branch.DEFAULT, VersionId.of("v0"), retitle("no"), LOG,
                            "scott", null, MINE));

            assertTrue(declined.getMessage().contains("RepositoryEndpointWithoutTheCheck"),
                    "the refusal does not name what could not honour it");
            assertFalse(endpoint.committed, "it committed anyway, dropping the declaration");
        }

        /** And a null declaration still reaches the plain commit, so such an endpoint is otherwise unaffected. */
        @Test
        void but_an_undeclared_commit_goes_through_it_untouched() {
            RepositoryEndpointWithoutTheCheck endpoint = new RepositoryEndpointWithoutTheCheck();

            endpoint.commitDeclaring(PROJECT, Branch.DEFAULT, VersionId.of("v0"), retitle("ok"), LOG, "scott",
                    null, null);

            assertTrue(endpoint.committed);
        }
    }

    /** The smallest endpoint that inherits every default: enough to pin what the default does. */
    private static final class RepositoryEndpointWithoutTheCheck
            implements com.humanfactor.emf.repository.api.RepositoryEndpoint {
        boolean committed;

        @Override
        public Version commit(String projectId, String branch, VersionId expectedBase, ChangePackage cp,
                              LogMessage log, String owner) {
            committed = true;
            return null;
        }

        @Override
        public VersionId headOf(String projectId, String branch) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<com.humanfactor.emf.repository.operation.AbstractOperation> getChanges(
                String projectId, VersionId from, VersionId to) {
            throw new UnsupportedOperationException();
        }

        @Override
        public com.humanfactor.emf.repository.api.LockToken acquireLock(String projectId, String owner) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void releaseLock(String projectId, com.humanfactor.emf.repository.api.LockToken token) {
            throw new UnsupportedOperationException();
        }
    }
}
