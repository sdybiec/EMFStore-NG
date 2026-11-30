---
hide:
  - navigation
  - toc
---

# Vellum { .vl-sr-only }

<div class="wordmark" markdown>

![Vellum — Every change, written to last.](../../docs/branding/vellum-wordmark-light.svg#only-light)
![Vellum — Every change, written to last.](../../docs/branding/vellum-wordmark-dark.svg#only-dark)

</div>

**Vellum** is an operation-based, offline-capable **version control repository for EMF models**. Instead of
versioning a model's serialized files, it records the *operations* that change it, so conflict detection, merging,
history and diffing all happen on the model, never on text. Clients edit in parallel, even offline, and sync with a
server that keeps the full, fine-grained history.

<div class="grid cards vl-two" markdown>

-   :material-hammer-wrench: **Build from source**

    ---

    Maven and Java 17, with nothing to install by hand. The whole product, workbench included, in one command.

    [Get started](getting-started/build.md)

-   :material-sync: **Share a model and sync it**

    ---

    Two workspaces, offline edits on both sides, one head. The core loop in tested code.

    [Read the guide](guides/share-and-sync.md)

-   :material-source-merge: **How sync works**

    ---

    Commit, update and sync, and why merging operations cannot corrupt a model.

    [The concepts](concepts/how-sync-works.md)

-   :material-book-open-variant: **Design notes**

    ---

    The specification, the ADRs and the design notes, where every decision is argued out.

    [Browse them](../../docs/README.md)

</div>

Vellum works with **Cambium**, for model evolution across metamodel versions, and **Tessera**, for partitioning
large models.
