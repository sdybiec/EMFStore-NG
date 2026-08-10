/**
 * Conformance test-kit for the offline client-kit seams (ADR 0004). Ships two things downstream client authors
 * reuse: <b>in-memory fakes</b> ({@link com.humanfactor.emf.repository.clientkit.testkit.InMemoryBlobTransport},
 * {@link com.humanfactor.emf.repository.clientkit.testkit.InMemoryFileNodeStore}) for driving the kit's view-models
 * headlessly, and <b>contract base classes</b>
 * ({@link com.humanfactor.emf.repository.clientkit.testkit.BlobTransportContract},
 * {@link com.humanfactor.emf.repository.clientkit.testkit.FileNodeStoreContract}) that a test extends to prove its
 * own binding of a seam behaves like every other. Running a contract against the fake, the production HTTP binding,
 * and any future binding is what makes the shared layer's implementations provably agree — and is how the
 * {@code getBlob}-missing-blob contract (absent → {@code null}, not an exception) stays enforced.
 *
 * <p>JUnit is a compile-scope dependency here because the contract classes are JUnit test superclasses meant to be
 * shipped and extended — unusual for production code, standard for a TCK.
 */
package com.humanfactor.emf.repository.clientkit.testkit;
