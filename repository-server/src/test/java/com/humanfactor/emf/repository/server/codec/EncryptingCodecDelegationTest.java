package com.humanfactor.emf.repository.server.codec;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * <b>Every {@link VersionCodec} method is declared on {@link EncryptingVersionCodec}, because a {@code default}
 * it forgets is a whole-deployment feature silently switched off.</b>
 *
 * <h2>Why this guard exists now and not before</h2>
 *
 * {@code CachingProviderDelegationTest} makes exactly this argument one layer up, about
 * {@code PersistenceProvider} defaults and the caching decorator — *"the omission compiles and the decorator
 * silently answers the interface's empty default instead of the store's real value — which is how this class
 * lost the metamodel catalog."* The codec decorator had no such guard, and the failure it would have caught
 * had already happened by a different route: partition-scoped reads were unavailable on every node with
 * {@code vellum.encryption-at-rest}, for every project at every snapshot interval, because the store asked
 * {@code codec instanceof BinaryVersionCodec} rather than asking the codec.
 *
 * <p>Fixing that moved the capability onto the interface as a {@code default} returning empty — which is the
 * right shape and also **precisely the trap the caching guard was written for**. A future decorator, or a
 * future interface method, that this class does not override would re-create the same silent total failure.
 * So the guard arrives with the fix rather than after the next outage.
 *
 * <h2>What a failure here means</h2>
 *
 * Not "a method is missing" but "this decorator answers for a capability it does not have". The named method
 * returns the interface's neutral value — empty, zero, false — on every encrypted deployment, while every test
 * that does not encrypt stays green. That asymmetry is why reflection is the right instrument: no fixture
 * enumerates the interface, and the one that would have to be maintained by hand is the thing this project has
 * watched drift four times.
 */
class EncryptingCodecDelegationTest {

    /**
     * <b>The four defaults that are safe without being declared, and why the caching layer's categorical rule
     * does not transfer.</b> Found by this guard's own first run, which named them and was wrong to:
     *
     * <ul>
     *   <li>{@code encodeTo} → {@code out.write(encode(...))}</li>
     *   <li>{@code sizeOf} → {@code CountingSink} + {@code encodeTo} → {@code encode}</li>
     *   <li>{@code decode(id, data, counter)} → {@code decode(id, data)}</li>
     *   <li>{@code branchOf} → {@code decode(id, data).branch()}</li>
     * </ul>
     *
     * Every one routes through {@code encode} or {@code decode}, **both of which this decorator declares**, so
     * each already seals or opens. {@code CachingProviderDelegationTest} is categorical because the defaults it
     * polices answer the interface's *neutral* value — empty, false — reaching nothing the decorator overrode.
     * These reach the cipher by construction. A categorical rule here would demand four overrides that could
     * only re-state what the defaults already do correctly, and `branchOf` would get slower for it: its default
     * costs a full decode, which on an encrypted blob is the only way to read a header out of ciphertext
     * anyway.
     *
     * <p><b>The list is an allow-list and the guard fails closed</b>, which is the half that matters. A new
     * {@code default} on {@code VersionCodec} is named here until someone states why it is safe — so the
     * failure mode is a red test and a sentence to write, never a capability silently off on encrypted nodes.
     * That is the opposite drift direction from the four hand-maintained counts this project has watched go
     * stale: this one cannot be wrong in the dangerous direction without being red.
     */
    private static final List<String> SAFE_BY_ROUTING = List.of(
            "branchOf", "decode", "encodeTo", "sizeOf");

    @Test
    void theEncryptingDecoratorDeclaresEveryInterfaceMethodItCannotSafelyInherit() {
        List<String> notOverridden = Arrays.stream(VersionCodec.class.getMethods())
                .filter(m -> !Modifier.isStatic(m.getModifiers()))
                .filter(m -> !declaredOn(EncryptingVersionCodec.class, m))
                .filter(m -> !SAFE_BY_ROUTING.contains(m.getName()))
                .map(EncryptingCodecDelegationTest::signature)
                .distinct()
                .sorted()
                .toList();

        assertEquals(List.of(), notOverridden,
                "EncryptingVersionCodec does not declare these VersionCodec methods, and they are not on the "
                        + "SAFE_BY_ROUTING list. Where the method is `default`, the omission compiles and this "
                        + "decorator answers the interface's neutral value on every encrypted node while every "
                        + "unencrypted test stays green -- which is how partition-scoped reads came to be off "
                        + "on all of them. Either decrypt and delegate to `base`, as decode/metadataOf/"
                        + "lazySnapshot do, or add it to SAFE_BY_ROUTING with the route that reaches the cipher");
    }

    /**
     * And the allow-list earns its place: each name on it must still be a real {@code VersionCodec} method, so
     * a renamed or removed interface method cannot leave a stale exemption quietly widening the rule above.
     */
    @Test
    void everyExemptionNamesAMethodThatStillExists() {
        List<String> known = Arrays.stream(VersionCodec.class.getMethods()).map(Method::getName).distinct().toList();
        List<String> stale = SAFE_BY_ROUTING.stream().filter(name -> !known.contains(name)).sorted().toList();

        assertEquals(List.of(), stale,
                "SAFE_BY_ROUTING exempts names VersionCodec no longer declares. A stale exemption widens the "
                        + "guard silently, which is the failure this whole class is about");
    }

    /** A check on the check: the interface really does carry defaults for this rule to be about. */
    @Test
    void theInterfaceHasDefaultMethodsForThisRuleToBeAbout() {
        long defaults = Arrays.stream(VersionCodec.class.getMethods()).filter(Method::isDefault).count();
        assertTrue(defaults > 0,
                "VersionCodec has no default methods, so this guard is checking nothing -- if the interface "
                        + "changed shape, retire the guard deliberately rather than leaving it green");
    }

    /**
     * And the capability that occasioned the guard is one of them, named rather than left to the sweep above.
     * The general rule would still pass if {@code lazySnapshot} were removed from the interface entirely, which
     * is the one change that would restore the original defect.
     */
    @Test
    void lazySnapshotIsOneOfThoseDefaultsAndIsDeclaredHere() {
        Method onInterface = Arrays.stream(VersionCodec.class.getMethods())
                .filter(m -> m.getName().equals("lazySnapshot"))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "VersionCodec no longer declares lazySnapshot. If the store went back to asking "
                                + "`codec instanceof BinaryVersionCodec`, partition-scoped reads are off on "
                                + "every encrypted node again"));

        assertTrue(onInterface.isDefault(), "it is the default whose omission would be silent");
        assertTrue(declaredOn(EncryptingVersionCodec.class, onInterface),
                "and the encrypting decorator must declare it, or encrypted nodes answer 'cannot scope'");
        assertTrue(declaredOn(BinaryVersionCodec.class, onInterface),
                "as must the codec that actually walks the spans");
    }

    private static boolean declaredOn(Class<?> type, Method method) {
        try {
            type.getDeclaredMethod(method.getName(), method.getParameterTypes());
            return true;
        } catch (NoSuchMethodException absent) {
            return false;
        }
    }

    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }
}
