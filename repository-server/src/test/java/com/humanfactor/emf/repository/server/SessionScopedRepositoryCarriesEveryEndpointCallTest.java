package com.humanfactor.emf.repository.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.api.CommitRejectedException;
import com.humanfactor.emf.repository.api.LockToken;
import com.humanfactor.emf.repository.api.RepositoryEndpoint;
import com.humanfactor.emf.repository.change.ChangePackage;
import com.humanfactor.emf.repository.change.LogMessage;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.Version;
import com.humanfactor.emf.repository.version.VersionId;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link SessionScopedRepository} must override <b>every</b> method of {@link RepositoryEndpoint} — the defaults
 * included — because it is the server-side half of a trap this codebase has now fallen into twice.
 *
 * <h2>The trap</h2>
 * A concrete class resolves an inherited interface default <em>locally</em>. On a client stub that means the
 * call never reaches the wire; on this class — which is what every guarded transport serves, because Hessian RPC
 * dispatches the bare interface and a session has nowhere else to live — it means the call never reaches
 * {@link SecuredRepositoryService}, even though the capability is sitting one delegation away. Both halves fail
 * the same way: the method exists, it is public, it returns the right type, and it does the wrong thing.
 *
 * <ul>
 *   <li>The first instance was the commit idempotency token on {@code HessianRpcClient}, which silently made
 *       spec §14.3 at-least-once over that port. {@code HessianRpcClientSurfaceTest} is the client-side guard
 *       that came out of it.</li>
 *   <li>The second was found here, by extending that guard to this class while adding the metamodel-skew check:
 *       {@code renewLock} was inherited, so <b>every guarded Hessian route answered "this endpoint cannot renew
 *       a lease"</b> while {@code SecuredRepositoryService.renewLock} existed. Per that default's own contract a
 *       caller reads {@code null} as "no renewal here" and runs on the lease it was granted — so a long
 *       critical section could lose the project it was entitled to keep, with nothing failing to say so.</li>
 * </ul>
 *
 * <p>So this is structural rather than behavioural: a new {@code default} on {@code RepositoryEndpoint} fails
 * here, on the build that adds it, instead of becoming another capability the guarded transports quietly decline.
 *
 * <p><b>What it deliberately does not cover.</b> {@code RemoteRepositoryService} and
 * {@code HybridRepositoryClient} each inherit the five drift-detection defaults ({@code stateDigest},
 * {@code storedDigest}, {@code historyChain}, {@code canonicalForm}, {@code checkoutVersion}). Every one of
 * those defaults <em>throws</em>, naming the class that cannot serve it — the loud failure mode, which is a
 * missing capability rather than a silent one, and a separate piece of work. The trap this guards is the quiet
 * kind: a default that answers.
 */
class SessionScopedRepositoryCarriesEveryEndpointCallTest {

    private static final String PROJECT = "library";
    private static final String MINE = "http://example.org/library/2.0.0";
    private static final String THEIRS = "http://example.org/library/1.1.0";
    private static final ModelElementId BOOK = ModelElementId.fromString("book");
    private static final LogMessage LOG = new LogMessage("alice", Instant.EPOCH, "edit");

    /**
     * <b>Every interface this adapter serves, not just the first one.</b> This enumerated
     * {@code RepositoryEndpoint} alone for as long as it existed, while the class has always implemented
     * <b>four</b> — {@code RepositoryEndpoint}, {@code SnapshotSource}, {@code ProjectManagementEndpoint},
     * {@code MetamodelEndpoint} — and {@code JettyHessianServer} serves <b>three</b> of them on their own
     * routes. So the paragraph above claiming "a new {@code default} fails here, on the build that adds it"
     * was true of one interface in four, and a quiet default on either of the other two guarded routes would
     * have passed exactly as {@code renewLock} did. The trap was documented, the guard was written, and the
     * guard covered a quarter of the surface it described.
     *
     * <p>The set is taken from {@code getInterfaces()} rather than listed, so a fifth interface on this class
     * is covered by existing — which is the fix for the gap and not merely for its instance. Transitive, because
     * an interface that extends another contributes the parent's methods to the same dispatch.
     */
    @Test
    void theGuardedAdapterOverridesEveryMethodOfEveryInterfaceItServes() {
        List<Class<?>> served = interfacesOf(SessionScopedRepository.class);

        // Anti-vacuity: the whole point of deriving the set is that it is bigger than one, and an empty or
        // single-element set would restore the gap this test was broadened to close while staying green.
        assertTrue(served.size() >= 4,
                "expected the adapter's full interface set, found " + served + " — the derivation, not the "
                        + "class, is the likely defect");

        List<String> inherited = served.stream()
                .flatMap(i -> Arrays.stream(i.getMethods()))
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !declaredBy(SessionScopedRepository.class, m))
                .map(m -> m.getDeclaringClass().getSimpleName() + "." + m.getName())
                .distinct()
                .sorted()
                .toList();

        assertTrue(inherited.isEmpty(),
                "SessionScopedRepository inherits " + inherited + " rather than overriding it. An inherited "
                        + "default runs here instead of reaching SecuredRepositoryService, so every guarded "
                        + "transport silently loses whatever that method promises — which is how lease renewal "
                        + "came to be unavailable over Hessian. Override it and delegate with the session.");
    }

    /** Every interface the class implements, transitively, each one a Hessian dispatch surface. */
    private static List<Class<?>> interfacesOf(Class<?> type) {
        java.util.Set<Class<?>> all = new java.util.LinkedHashSet<>();
        java.util.Deque<Class<?>> pending = new java.util.ArrayDeque<>(Arrays.asList(type.getInterfaces()));
        while (!pending.isEmpty()) {
            Class<?> next = pending.removeFirst();
            if (all.add(next)) {
                pending.addAll(Arrays.asList(next.getInterfaces()));
            }
        }
        return List.copyOf(all);
    }

    /**
     * And the behavioural half for the call this guard was extended for: a declared metamodel reaches the
     * guarded service, and a mismatch is refused there rather than on this adapter's own stack.
     */
    @Test
    void aDeclaredMetamodelReachesTheGuardedService() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        SessionId session = sessions.login(new com.humanfactor.emf.repository.security.Credentials("alice", "pw")).id();
        Version root = secured.share(session, PROJECT, seed(), LOG, MINE, null, null);
        RepositoryEndpoint endpoint = new SessionScopedRepository(secured, session);

        Version ok = endpoint.commitDeclaring(PROJECT, Branch.DEFAULT, root.id(), retitle("ok"), LOG, "alice",
                null, MINE);
        assertEquals(ok.id(), endpoint.headOf(PROJECT, Branch.DEFAULT));

        CommitRejectedException refused = assertThrows(CommitRejectedException.class,
                () -> endpoint.commitDeclaring(PROJECT, Branch.DEFAULT, ok.id(), retitle("no"), LOG, "alice",
                        null, THEIRS));
        assertEquals(CommitRejectedException.Reason.METAMODEL_SKEW, refused.reason());
        assertEquals(ok.id(), endpoint.headOf(PROJECT, Branch.DEFAULT), "the refused commit left the head alone");
    }

    /** The renewal the guard found: this adapter extends a lease rather than reporting it cannot. */
    @Test
    void aLeaseRenewalReachesTheGuardedService() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        SessionId session = sessions.login(new com.humanfactor.emf.repository.security.Credentials("alice", "pw")).id();
        secured.share(session, PROJECT, seed(), LOG, MINE, null, null);
        RepositoryEndpoint endpoint = new SessionScopedRepository(secured, session);

        LockToken held = endpoint.acquireLock(PROJECT, "alice");
        LockToken renewed = endpoint.renewLock(PROJECT, held);

        assertTrue(renewed != null,
                "the guarded adapter answered 'this endpoint cannot renew a lease', which a caller reads as "
                        + "'run on the lease you were granted' — so a long sync over any guarded transport can "
                        + "lose the project while the server was willing to extend it");
    }

    /**
     * <b>The anonymous endpoint refuses on every surface, and its surface list is derived.</b>
     *
     * <p>{@code resolver(...)} answers a credential-less request with a {@code Proxy} that throws
     * {@link com.humanfactor.emf.repository.security.AuthenticationException} from every call, so the refusal travels
     * the transport's own error path instead of becoming a bare status. Its javadoc claims the proxy "implements
     * <em>every</em> surface this class does … and it keeps doing so when a surface gains a method or the port
     * gains a surface".
     *
     * <p><b>Half of that was false.</b> The surface list was four interface names typed by hand. A new method on
     * an existing surface is covered for free — reflection does not care — but a new <em>interface</em> on
     * {@code SessionScopedRepository} reached nothing, so an anonymous call on the fifth surface would have died
     * on precisely the cast this proxy exists to prevent. The guarantee for methods was quietly doing duty for
     * the guarantee about surfaces, in one sentence that asserted both.
     *
     * <p>So this asserts the parity the prose claims, against {@code getInterfaces()} rather than a list, which
     * is also what the production side now derives. The structural test above makes a new interface's methods get
     * overridden; without this one, nothing made the anonymous path learn the interface existed.
     */
    @Test
    void theAnonymousEndpointImplementsEverySurfaceTheRealOneDoes() {
        RepositoryEndpoint anonymous = SessionScopedRepository.resolver(null).resolve(null);

        java.util.Set<Class<?>> real = new java.util.LinkedHashSet<>(
                Arrays.asList(SessionScopedRepository.class.getInterfaces()));
        java.util.Set<Class<?>> proxied = new java.util.LinkedHashSet<>(
                Arrays.asList(anonymous.getClass().getInterfaces()));

        assertTrue(real.size() >= 4, "expected the adapter's full interface set, found " + real);
        assertEquals(real, proxied,
                "the anonymous endpoint does not implement the same surfaces as the real one. A credential-less "
                        + "call on a surface it is missing fails on the binding's cast instead of raising "
                        + "AuthenticationException, so the client sees a connection failure where the server "
                        + "meant to say 'not authenticated'. Derive the proxy's surface list from "
                        + "getInterfaces() rather than typing it");

        // The behavioural half, on a surface that is NOT RepositoryEndpoint: the point of the extra surfaces is
        // that a call arriving on one of them refuses rather than dying on the cast, and asserting only through
        // RepositoryEndpoint would pass with a single-surface proxy.
        com.humanfactor.emf.repository.api.MetamodelEndpoint metamodels =
                (com.humanfactor.emf.repository.api.MetamodelEndpoint) anonymous;
        assertThrows(com.humanfactor.emf.repository.security.AuthenticationException.class,
                () -> metamodels.declarationOf(PROJECT),
                "an anonymous call on the metamodel surface did not raise AuthenticationException");

        // ...and Object's methods are the one thing the handler special-cases, because a proxy that throws from
        // toString is unusable in a log line. Asserted so that "every call throws" cannot be made true by
        // breaking them.
        assertTrue(anonymous.toString().contains("unauthenticated"),
                "the anonymous endpoint's toString should name what it is, not throw: " + anonymous);
    }

    /**
     * <b>Every override delegates <em>with the session</em>, which the structural tier cannot see.</b>
     *
     * <p>The tier above proves each method is overridden rather than inherited. That is the structural half of
     * the trap, and the trap's own description is behavioural: *"the method exists, it is public, it returns the
     * right type, and it does the wrong thing."* An override that delegates to something unsecured, or to the
     * secured service with a session it invented, is overridden, is green up there, and has no access control.
     * <p><b>This paragraph claimed "nothing asserted otherwise for any call but one", and that was false.</b>
     * {@code HessianSessionExpiryTest.everyRouteRefusesAnExpiredSessionWithoutARefresher} asserts four calls —
     * {@code sync().headOf}, {@code projects().listProjects}, {@code metamodels().catalogNsUris} and
     * {@code checkout} — refuse an <em>expired</em> session, which is an unresolvable session and therefore the
     * same property this test generalises. The claim was made from reading one file and concluding about the
     * tree.
     *
     * <p>What this adds over it is completeness and locality: <b>every</b> method of every served interface
     * rather than four representative ones, driven in-process on the adapter rather than over Hessian, plus the
     * ordering assertion below. A defect in the twentieth method is what four representatives cannot see.
     *
     * <p>So: build the adapter on a session that was never issued, drive <b>every</b> method of every surface it
     * serves, and require {@link com.humanfactor.emf.repository.security.AuthenticationException} from each.
     * A method that answers never consulted {@code SessionManager}, because resolving an unissued id cannot
     * succeed.
     *
     * <p><b>The exception type is the whole assertion, not "it threw".</b> Arguments here are type-defaults —
     * nulls, zeros and {@code "x"} — so almost every one of these calls would also throw if the session check
     * were skipped and argument validation ran instead. Accepting any {@code RuntimeException} would therefore
     * pass on an adapter with no session check at all, which is the defect.
     *
     * <p><b>What the second assertion does and does not pin, measured by injecting both.</b> It reads
     * "refused, but not for the session", which is validation ordered before authentication — and it is live:
     * a dereference of the {@code byte[]} argument placed above the delegation in {@code uploadMetamodel} is
     * caught, as {@code MetamodelEndpoint.uploadMetamodel -> NullPointerException}. But it only sees validation
     * that the <em>type-defaults actually trip</em>. The first attempt at this injection was
     * {@code if (projectId.isEmpty()) throw …}, and {@code defaultFor} hands strings {@code "x"}, so the check
     * passed and <b>the test stayed green on a real ordering defect</b>. This paragraph originally claimed the
     * assertion "pins the ordering"; it pins the ordering for arguments whose default is rejected, which is
     * every object parameter and no string one. Stated rather than fixed by making the defaults hostile: an
     * empty string would trip emptiness checks and miss length ones, and the fix for a sampled argument space
     * is not a different sample.
     */
    @Test
    void everyOverrideRefusesASessionThatWasNeverIssued() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        SessionManager sessions = new SessionManager(users);
        SecuredRepositoryService secured =
                new SecuredRepositoryService(service, sessions, new AclAuthorizationStrategy());
        SessionScopedRepository adapter =
                new SessionScopedRepository(secured, new SessionId("never-issued-session-id"));

        List<Class<?>> served = interfacesOf(SessionScopedRepository.class);
        List<String> answered = new java.util.ArrayList<>();
        List<String> wrongFailure = new java.util.ArrayList<>();
        int refused = 0;

        for (Class<?> surface : served) {
            for (Method m : surface.getMethods()) {
                if (Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Object[] args = Arrays.stream(m.getParameterTypes())
                        .map(SessionScopedRepositoryCarriesEveryEndpointCallTest::defaultFor)
                        .toArray();
                try {
                    m.invoke(adapter, args);
                    answered.add(surface.getSimpleName() + "." + m.getName());
                } catch (java.lang.reflect.InvocationTargetException thrown) {
                    Throwable cause = thrown.getCause();
                    if (cause instanceof com.humanfactor.emf.repository.security.AuthenticationException) {
                        refused++;
                    } else {
                        wrongFailure.add(surface.getSimpleName() + "." + m.getName() + " -> "
                                + cause.getClass().getSimpleName());
                    }
                } catch (IllegalAccessException unreachable) {
                    throw new AssertionError(unreachable);
                }
            }
        }

        // Anti-vacuity: an empty or tiny method set would make every assertion below trivially true, and the
        // reflection here is exactly the kind of thing that silently resolves to nothing.
        assertTrue(refused + answered.size() + wrongFailure.size() >= 40,
                "expected the served surfaces' full method set, saw only "
                        + (refused + answered.size() + wrongFailure.size()) + " calls — the reflection, not the "
                        + "adapter, is the likely defect");

        assertEquals(List.of(), answered,
                "these methods answered a session that was never issued, so they do not reach "
                        + "SecuredRepositoryService with the session this adapter was built for. Each is "
                        + "overridden — the structural tier is green — and each is an unauthenticated call "
                        + "served over every guarded transport");
        assertEquals(List.of(), wrongFailure,
                "these methods refused, but not for the session. With type-default arguments that means "
                        + "validation ran before authentication, so an anonymous caller learns which arguments "
                        + "a method would have accepted — and the refusal this test is looking for is being "
                        + "produced by something other than the access check");
    }

    /** A harmless value of each parameter type, so the session check is what the call reaches first. */
    private static Object defaultFor(Class<?> type) {
        if (!type.isPrimitive()) {
            return type == String.class ? "x" : null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == int.class) {
            return 0;
        }
        throw new AssertionError("no default for primitive " + type);
    }

    private static InMemoryProject seed() {
        InMemoryProject p = new InMemoryProject();
        ModelElement book = ModelElement.create(BOOK, "Book");
        book.setAttribute("title", "orig");
        p.addElement(book);
        return p;
    }

    private static ChangePackage retitle(String to) {
        return new ChangePackage(List.of(new AttributeOperation(BOOK, "title", "orig", to)), LOG);
    }

    private static boolean declaredBy(Class<?> type, Method method) {
        try {
            type.getDeclaredMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }
}
