# `docs-site/` — the Vellum documentation site (prototype)

The user-facing docs, built with [MkDocs](https://www.mkdocs.org/) and
[Material for MkDocs](https://squidfunk.github.io/mkdocs-material/), the same setup as
[ModelForge's site](https://sdybiec.github.io/ModelForge/). Everything else under `docs/` (the specification,
ADRs, design notes, the ledger) stays where it is; the site links to it on GitHub.

```sh
python3 docs-site/build.py                          # what CI runs: strict build, then the injections below
python3 -m venv .venv && .venv/bin/pip install -r docs-site/requirements.txt
.venv/bin/mkdocs serve -f docs-site/mkdocs.yml      # live preview at http://127.0.0.1:8000
```

`build.py` is the 57th gate check, in `supply-chain`'s `docs-site` job. It provisions its pinned MkDocs in a
virtualenv under `~/.cache/vellum`, outside the tree, so the first run needs PyPI. It builds into a temporary
directory. Don't build by hand with `-q`: it hides warnings, and in strict mode a hidden warning does not fail the
build.

## What the build checks

`build.py` runs the strict build, and requires the hook to report at least five code blocks checked, since a marker
pattern that stops matching checks nothing and passes. Every file the site serves from the repository's `docs/`
tree must be linked from a page. Then it builds a temporary copy once per fault in its `INJECTIONS`, one fault each
time: a drifted code block, a block naming a missing section, a link to a missing page, a missing image, a hook that
publishes an allowed file no page links, a link to an explainer that links private claude.ai artifacts, and a
design note linked outside a contributors box, and a deep dive whose note has changed. Each must fail the build,
naming the fault. The build must also check at least six drawn-from notes.

[`hooks.py`](hooks.py) makes the pages a site without changing them, so each still reads on GitHub:

- **Code from tested source.** A code block marked `<!-- source: <path>#<section> -->` must equal that section of
  the file, between its `docs:start <section>` and `docs:end <section>` comments. The guide's blocks come from
  `ExtendedLibraryGoldenPathsTour`, which `ExtendedLibraryGoldenPathsTourTest` runs on every build. A block that
  drifts, or a section that is gone, fails the build.
- **Links.** A relative link to another page or to a mounted file is checked by MkDocs. One to anywhere else in
  the repository becomes a GitHub link, on the branch `extra.repo_branch` names. A link to nothing fails the build.
- **Documents served where they live.** `extra.pages_from` maps a site page to a document in the repository, so
  the operator docs are pages without a second copy. Their links resolve from their own directory: to another served
  document they become site links, checked like any other.
- **Explainers, and what they link.** The rendered explainers in `docs/design/rendered/` and the hand-authored pages
  in `docs/published/` are standalone HTML, which MkDocs never reads, so the hook reads their links itself. A
  relative link to a file the patterns allow is mounted too (the Golden Paths explainer brings the Extended Library
  tour it links), and anything else it links, or a claude.ai artifact (private to its owner), fails the build. That
  is why only seven are on the site: the others link design notes or artifacts. A link to an explainer carries an
  **explainer** badge, since the page has no site navigation. The rendered ones are locked to their notes by
  `RenderedTwinsTest`. Nothing locks the published ones, which are hand-authored.
- **Design notes only in a contributors box.** A page written for the site may link a design note or an ADR
  (`docs/design/`, `docs/adr/`) only inside `!!! contributors "For contributors"`; elsewhere it fails the build.
  Those notes are the argued record for people building Vellum, and a new reader sent into one is lost. The
  rendered explainers are exempt, and so are the served operator docs, which are the repository's own text.
- **Deep dives are locked to their notes.** A Concepts page written *from* design notes, rather than quoting them,
  lists them in its front matter as `drawn_from: {path: hash}`, the first 16 hex of each note's SHA-256. When a
  note changes the build fails, naming the page and the new hash, until someone has read the page against the note
  and recorded it. This is `RenderedTwinsTest`'s lock, for the site. *Conflicts and merging* and *Working offline*
  are the two today, drawn from eight notes between them.
- **Repository links are marked.** Any link that still leads into the repository, to the specification, a design
  note, an ADR or code, is drawn with a **source** badge and titled as leaving the site. The repository is private,
  so it needs access.
- **One copy of each asset, and only the ones shown.** The wordmark and the pre-rendered diagrams are served from
  `docs/branding/` and `docs/diagrams/` at their repository paths, not copied. `extra.mount` says where a page may
  take a file from, and a file is served only if a page links it. The site is public while the repository is
  private, so the rest of those directories stays unpublished. Today that is the two wordmarks and three of the
  diagrams.

## Pages

| Page | Source of its claims |
|---|---|
| Home | the README's opening |
| Build from source | the README's build sections, and `CLAUDE.md`'s CI runner |
| Share a model and sync it | the Golden Paths tour, scenes 1–5, quoted |
| How sync works | §7 of the specification, and its rendered diagrams |
| Conflicts and merging, Working offline | written from the design notes each names in `drawn_from`, and locked to them |
| Make a generated EMF editor Vellum-aware | **is** `docs/vellum-generated-editor-guide.md`, served from there |
| Operate | its landing page follows `docs/README.md`'s operator and diagnosis reading paths; the 22 pages under it **are** the operator docs in `docs/`, served from there by `extra.pages_from`, not copies |

## Publishing

The `docs-pages` workflow publishes the site to **https://sdybiec.github.io/EMFStore-NG/**. It runs
`build.py --site-dir _site`, which writes the site only after every check above has passed, and deploys that. It
runs on dispatch only and refuses any ref but `main`. `main` moves only to a commit a full sweep passed on, so the
published site never shows an unswept commit. Pages is set to deploy from GitHub Actions in the repository's
settings.

The repository is private and the site is not. Its links into the repository (source files, design notes) answer
404 to anyone without access to it.

Material for MkDocs reaches end of life on 2027-05-05, as its own build banner says. Its successor, Zensical,
reads `mkdocs.yml`; the hook here is plain MkDocs API and would need checking against it.
