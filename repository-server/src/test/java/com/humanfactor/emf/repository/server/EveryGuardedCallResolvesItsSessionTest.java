package com.humanfactor.emf.repository.server;

import com.humanfactor.emf.repository.security.AclAuthorizationStrategy;
import com.humanfactor.emf.repository.security.AuthenticationException;
import com.humanfactor.emf.repository.security.InMemoryAuthenticationStrategy;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.security.SessionManager;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;

import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every method of the access-control gate that takes a {@code SessionId} refuses one that was never
 * issued.</b>
 *
 * <h2>Why the gate itself, and not only the adapter in front of it</h2>
 *
 * {@code SessionScopedRepositoryCarriesEveryEndpointCallTest} asks this of the session-scoped adapter: 40-odd
 * endpoint calls, each required to refuse an unissued session. That guards the <em>adapter's</em> overrides —
 * that each one reaches {@link SecuredRepositoryService} carrying the session it was built for. It says nothing
 * about what happens once the call arrives, and the adapter is one of several callers: the JSON port's handlers
 * call the gate directly, as does the admin surface, the gateway, and the launcher's own scheduled work.
 *
 * <p>So the question one surface over: <b>is there a method on the gate that takes a session and never resolves
 * it?</b> Such a method is an unauthenticated path for every caller at once, and no unit test that drives the
 * gate with a session it just created by logging in can see it.
 *
 * <p><b>What this adds over the adapter test, measured rather than asserted.</b> This javadoc first claimed such
 * a defect "would be invisible to the adapter test, which would faithfully pass the session to a method that
 * ignores it". <b>That is false, and one injection said so.</b> Removing the {@code sessions.resolve(sid)} from
 * {@code catalogNsUris} reddens <em>both</em> tests — the adapter passes the session, the gate ignores it, the
 * adapter's call answers, and its own assertion fires naming
 * {@code MetamodelEndpoint.catalogNsUris}. For every gate method the adapter exposes, the two tests catch the
 * same defect.
 *
 * <p>The real addition is the complement, and <b>the first figure written here for it was wrong</b>. It said 15
 * names, computed as the gate's session-taking names minus the names declared on the adapter's four interfaces
 * — and <b>the adapter renames</b>: {@code declarationOf} calls {@code declaration},
 * {@code contentTypeOf} calls {@code contentType}, {@code metamodelOf} calls {@code metamodel},
 * {@code branches} calls {@code getBranches}. A name-difference is not an unreachability. The injection that
 * exposed it was removing the {@code guard(...)} from {@code getBranches}, which that list called
 * adapter-invisible and which reddened the adapter test immediately.
 *
 * <p>Measured from the adapter's own {@code secured.X(...)} call sites instead — the reachability relation
 * rather than a spelling coincidence — <b>38 of the 48 are reached through the adapter and 10 are not</b>:
 * {@code grantAccess}, {@code quotaUsage}, {@code tenantQuotaUsage}, {@code differences},
 * {@code getHistoryTouching}, {@code getVersionMetadata}, {@code conformanceSchemaOf},
 * {@code checkoutPartition}, {@code checkoutPartitionAt}, {@code resolve}. Those reach the gate from the JSON
 * port's handlers, the admin surface and the gateway, and the Hessian adapter cannot speak for them. An
 * access-grant call and two quota reads are in that list, which is the answer to "is the complement worth a
 * test of its own".
 *
 * <p>There are <b>56</b> such methods against 77 public ones, and only <b>ten</b> literal
 * {@code sessions.resolve(} calls in the file — the rest authenticate transitively, through the authorization
 * check or an operator helper. That ratio is exactly why this is asserted behaviourally rather than by reading:
 * a grep for the resolve call would report 46 false positives, and a reader checking by eye has 56 paths to
 * follow.
 *
 * <h2>What the assertion is, and the vacuity it has to avoid</h2>
 *
 * Arguments are type-defaults, so a method that skipped authentication would very likely throw anyway on a null
 * change package or an unknown project. <b>Accepting any {@code RuntimeException} would therefore pass on a gate
 * with no access control at all.</b> The exception must be {@link AuthenticationException}, which only
 * {@link SessionManager#resolve} produces for an id that was never issued.
 *
 * <p>The same limit as the adapter test applies and is worth repeating rather than cross-referencing: a method
 * that validates an argument <em>before</em> authenticating is caught only when the type-default trips that
 * validation. The first injection of that rule on the adapter — an emptiness check against a default of
 * {@code "x"} — stayed green, and the fix for a sampled argument space is not a different sample.
 */
class EveryGuardedCallResolvesItsSessionTest {

    private static final SessionId NEVER_ISSUED = new SessionId("never-issued-session-id");

    @Test
    void everyMethodTakingASessionRefusesOneThatWasNeverIssued() {
        SecuredRepositoryService gate = gate();

        List<String> answered = new ArrayList<>();
        List<String> wrongFailure = new ArrayList<>();
        int refused = 0;

        for (Method m : SecuredRepositoryService.class.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    || !Arrays.asList(m.getParameterTypes()).contains(SessionId.class)) {
                continue;
            }
            Object[] args = Arrays.stream(m.getParameterTypes())
                    .map(EveryGuardedCallResolvesItsSessionTest::defaultFor)
                    .toArray();
            try {
                m.invoke(gate, args);
                answered.add(m.getName());
            } catch (InvocationTargetException thrown) {
                if (thrown.getCause() instanceof AuthenticationException) {
                    refused++;
                } else {
                    wrongFailure.add(m.getName() + " -> " + thrown.getCause().getClass().getSimpleName());
                }
            } catch (IllegalAccessException unreachable) {
                throw new AssertionError(unreachable);
            }
        }

        // Anti-vacuity. Every assertion below is satisfied by an empty method set, and reflection filtered on a
        // parameter type is exactly the thing that silently resolves to nothing after a signature change.
        int seen = refused + answered.size() + wrongFailure.size();
        assertTrue(seen >= 50,
                "expected the gate's session-taking methods, saw " + seen + " — the filter, not the gate, is "
                        + "the likely defect");

        assertEquals(List.of(), answered,
                "these methods on the access-control gate answered a session that was never issued, so they "
                        + "never resolved it. That is an unauthenticated path for every caller at once — the "
                        + "session-scoped adapter, the JSON handlers, the admin surface — and no test that "
                        + "logs in first can see it");
        assertEquals(List.of(), wrongFailure,
                "these methods refused, but not for the session: with type-default arguments that means "
                        + "something ran before the access check, so an unauthenticated caller reaches logic "
                        + "it should not have reached and the refusal is coming from the wrong place");
    }

    // ---- fixture ---------------------------------------------------------------------------------------------

    private static SecuredRepositoryService gate() {
        RepositoryService service = new RepositoryService(new InMemoryPersistenceProvider());
        InMemoryAuthenticationStrategy users = new InMemoryAuthenticationStrategy().addUser("alice", "pw");
        return new SecuredRepositoryService(service, new SessionManager(users), new AclAuthorizationStrategy());
    }

    /** A harmless value per parameter type, so the access check is what the call reaches first. */
    private static Object defaultFor(Class<?> type) {
        if (type == SessionId.class) {
            return NEVER_ISSUED;
        }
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
}
