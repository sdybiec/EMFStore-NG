package com.humanfactor.emf.repository.clientkit.host;

/**
 * <b>The old name for {@link com.vellum.ui.host.UiExecutor}, kept so nothing published breaks.</b> New code
 * names the other one; this declares no member of its own and never will.
 *
 * <h2>Why the seam moved and this did not</h2>
 * The seam is toolkit-free and SDK-free — two methods over {@code Runnable} and {@code Supplier} — and it was
 * still unadoptable by the one tier that asked for it, because of where it was declared. ADR&nbsp;0020 step 6:
 * an embedder's architecture rule, enforced in bytecode and again by a sweep of every {@code src/main/java}
 * file, permits the name {@code com.humanfactor.emf.repository..} in exactly the two of their packages that own
 * persistence and migration. A state machine over a {@code Function} and a {@code BooleanSupplier} tripped it
 * for saying <i>repository</i>, so they wrote their own instead of reusing this.
 *
 * <p>The seam is therefore declared in {@code com.vellum.ui.host}, and this interface stayed behind because
 * {@code UiExecutor} was in release 0.2.2 and an external implementor must keep compiling.
 *
 * <h2>Why it is a sub-interface, which is the only shape Java offers</h2>
 * There is no type aliasing in Java, so an old name cannot re-export a new type; a sub-interface is the nearest
 * thing, and for this seam it is close. An external class that {@code implements} this keeps compiling
 * <em>and</em> stays assignable to the new type, and a caller handing one to a new API is fine — this declares
 * <b>two</b> abstract methods, so it is not a functional interface and there is no lambda-compatibility
 * question to answer. The break is one-directional and narrow: an external API whose <em>own parameter</em> is
 * typed to this name cannot be handed an instance that implements only the new one.
 *
 * <p><b>Whether this is ever removed is a release decision and nobody has taken it</b>, which is why there is
 * no {@code forRemoval}. A deprecation that promises a removal nobody has scheduled is a promise to an adopter
 * that this project has not made.
 *
 * @deprecated use {@link com.vellum.ui.host.UiExecutor}. This remains assignable to it, so the change is an
 *     import and nothing else.
 */
@Deprecated(since = "0.2.3")
public interface UiExecutor extends com.vellum.ui.host.UiExecutor {
}
