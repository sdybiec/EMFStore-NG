# Releasing Vellum

Five steps, and only one of them is irreversible.

```
mvn -Pbump -Dnewversion=X.Y.Z validate     # 1. state the new version everywhere
git commit -am "chore: state version X.Y.Z everywhere, ahead of the vX.Y.Z tag"
java tools/ReleaseGate.java --tag vX.Y.Z   # 2. prove every place agrees
git tag -a vX.Y.Z -m "Vellum X.Y.Z"        # 3. name that commit -- local, and still undoable
git push origin vX.Y.Z                     # 4. the irreversible one
                                           # 5. publish the draft release
```

**Step 3 was missing from this list.** It read as four steps, and the fourth pushed a tag that nothing
in the list had created: `git push origin vX.Y.Z` then stops with *src refspec vX.Y.Z does not match
any*, which costs somebody the time it takes to work out that the procedure is incomplete rather than
their checkout. Nothing is published wrongly by the omission — it fails before the irreversible step —
but the one document a person follows while cutting a release is the wrong place to leave a gap.

The `v` prefix is what `release.yml` fires on, and the tag is annotated so the release carries an
author, a date and a message of its own rather than borrowing the commit's. The gate at step 2 takes
the tag as a string and does not need it to exist yet, which is why it comes first: a disagreement is
cheaper to find before there is a ref to delete.

## Why the bump comes first

**A tag is a claim about a commit, not an instruction to mutate one.** `tools/ReleaseGate.java` refuses
unless every place this project states a version already says what the tag says, so a release is
reproducible from its tag: check it out, build it, get those artifacts. A workflow that ran
`versions:set` and committed would publish something that never existed in the history anybody
reviewed.

The version lives in more places than Maven's own poms — the transpiled engine's coordinates and the
server image's tag among them — which is why the bump is one command rather than `versions:set`. The
gate knows every place and names each one that disagrees; it has a `--self-test` that breaks each
surface in memory and checks it notices, and it runs on every ordinary build through `supply-chain`,
so it is not first exercised on the one commit where being wrong is least recoverable.

## What the tag push does, and what cannot be undone

Pushing `vX.Y.Z` runs `.github/workflows/release.yml`, which gates, builds and tests the full reactor
on that commit, then:

1. **Deploys the Maven artifacts to GitHub Packages.** This is the irreversible step. **A published
   version number cannot be withdrawn** — not retracted, not re-cut. Everything before it is a
   rehearsal and everything after it is editable.
2. Builds the SDK p2 repository and both products, and asserts it collected an archive per platform
   rather than trusting a glob. (The first rehearsal found the original glob publishing a
   Windows-only product set, because Tycho archives linux and macOS as `.tar.gz`.)
3. Creates the GitHub release **as a draft**, with those assets attached.

## Why the release is a draft

Because by then the irreversible part has already happened, and the release object is the last point
at which a person can look at what was actually built, read the asset list, and decide. Published
directly, that decision was made by a `git push` and nothing afterwards.

It is also the only place the notes can say anything. `--notes` in the workflow is a fixed string,
identical for every version; it cannot describe what a release changed. Write that in the draft,
then publish.

Nothing downstream reads a release as a signal — the p2 repository is consumed by unzipping an
attached asset, and anyone who needs it before the draft is published can take the same zip from the
workflow run. If that stops being true, the `--draft` flag is the line to revisit.

## Releasing without pushing a tag

An agent sandbox cannot push a tag (its proxy refuses tag pushes), so the release workflow can create
the tag itself. In the Actions tab, run **release** on `main` with the tag, e.g. `v1.0.0`, and
**publish** ticked. The run:

1. gates, as for a pushed tag, and also refuses unless it is running on `main` and the tag does not
   exist yet;
2. verifies the reactor;
3. creates the annotated tag on the commit it checked out, after verify passes and before anything is
   published, then starts `supply-chain` on the tag, because a tag created by the workflow's own token
   starts no other workflow;
4. publishes exactly as a tag push does: Maven artifacts, assets, a draft release.

Run it on the commit the bump is on, so the gate passes; the commit is `main`'s head when the run starts.
Pushing the tag yourself still works and remains the usual path.

## Rehearsing

`workflow_dispatch` on the release workflow, with the tag as input and **publish** left unticked: it gates, verifies the reactor and
builds every asset, and publishes nothing — no Packages deploy, no release object. The tag need not
exist yet. Use it when the release process itself has changed; the expensive half of a release is
worth testing without spending the irreversible half.
