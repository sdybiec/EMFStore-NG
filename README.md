<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/branding/vellum-wordmark-dark.svg">
  <img alt="Vellum — Every change, written to last." src="docs/branding/vellum-wordmark-light.svg" width="440">
</picture>

# Vellum

> *Every change, written to last.*

**Vellum** is an operation-based, offline-capable **version control repository for EMF
models**. Instead of versioning the serialized files of a model, Vellum records the
*operations* that change it — so conflict detection, merging, history and diffing all
happen on the model level, never the text level. Clients edit in parallel (even
offline) and synchronize with a server that keeps the full, fine-grained history.

Vellum understands your models, so an invalid serialization or a dangling link after a
merge simply cannot happen.

## Start here

| You want to… | Read |
|---|---|
| Understand the design end to end | [**Specification**](docs/EMFStore-NG-Specification.md) |
| See the diagrams | [`docs/diagrams/`](docs/diagrams/README.md) |
| Track what's built | [Implementation Status](IMPLEMENTATION.md) |

Core capabilities: operation-based change tracking · commit / update / sync with
optimistic concurrency · fine-grained conflict detection and interactive merging ·
branching history with differencing · pluggable authentication & authorization ·
offline work · model upgrade across metamodel versions (via **Cambium**) · large-model
partitioning (via **Tessera**).

## Build

Maven, **Java 17+**:

```bash
mvn test        # compile + run the test suite
mvn package     # build the jar
```

| | |
|---|---|
| Group ID | `com.humanfactor.emf` |
| Artifact ID | `emfstore` |
| Base package | `com.humanfactor.emf.emfstore` |

> **Vellum** is the product name; the Maven artifacts and the
> `com.humanfactor.emf.emfstore` library identity are unchanged — brand on top,
> library underneath. It joins the same family as **Cambium** (model evolution) and
> **Tessera** (model partitioning), both of which Vellum integrates.

## Status

Implemented against the phased plan (spec §17): **Phase 0** (operation model &
algebra) and **Phase 1** (client change tracking) are complete and tested. See
[IMPLEMENTATION.md](IMPLEMENTATION.md).
