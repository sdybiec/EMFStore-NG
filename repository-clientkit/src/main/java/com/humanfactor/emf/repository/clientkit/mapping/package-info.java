/**
 * The framework-neutral model-mapping seam (ADR 0008): the boundary between a metamodeling framework and Vellum's
 * generic, operation-versioned {@link com.humanfactor.emf.repository.model.Project Project} graph.
 *
 * <p>Vellum's core is, in effect, a metamodel-agnostic MOF runtime with operation-based versioning: it stores and
 * versions an identity-bearing typed object graph and never depends on EMF (or any framework). A
 * {@link com.humanfactor.emf.repository.clientkit.mapping.ModelMapper ModelMapper} adapts one framework to that core
 * — projecting its models to/from {@code Project} under an identifiable metamodel — and a
 * {@link com.humanfactor.emf.repository.clientkit.mapping.ModelMapperResolver ModelMapperResolver} looks the mapper up
 * from the metamodel id Vellum persists with a project. EMF is the first implementation (the workbench's
 * {@code EmfModelMapper} + metamodel registry); the seam is what makes "could another framework adapt?" reduce to
 * "implement this one interface" — provided the framework satisfies the structural contract documented on
 * {@code ModelMapper} (chiefly: stable, position-independent object identity).
 */
package com.humanfactor.emf.repository.clientkit.mapping;
