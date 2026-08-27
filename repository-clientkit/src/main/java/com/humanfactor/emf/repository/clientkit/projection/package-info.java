/**
 * The projection-cache seam: values derived from a read-only follower's neutral replica and kept in step with it
 * ({@code docs/design/projection-cache-reference-implementations.md}, phase 1).
 * {@link com.humanfactor.emf.repository.clientkit.projection.ProjectionCache} is deliberately small — a derived
 * value, the version it corresponds to, an advance notification, and a self-check — because the caching options it
 * carries ({@code docs/published/where-the-cache-goes.html}) differ in how they maintain that value, not in what
 * the value must be.
 *
 * <p>Metamodel-neutral by construction: it names only {@code Project}-level types, so a memo over a neutral query
 * and a typed EMF projection implement the same interface from different modules. EMF-specific implementations
 * belong in {@code repository-clientkit-emf}; nothing here may depend on EMF, and nothing here belongs in
 * {@code repository-core}, which is framework-free and transpiled to JavaScript.
 *
 * <p>The conformance contract every implementation must satisfy lives in
 * {@code com.humanfactor.emf.repository.clientkit.testkit.ProjectionCacheContract}.
 */
package com.humanfactor.emf.repository.clientkit.projection;
