# `third-party/m2` — vendored build plugins

A Maven repository layout checked into this tree, wired in by [`.mvn/maven.config`](../../.mvn/maven.config) as a
read-only local-repository *tail* (`maven.repo.local.tail`, Maven 3.9+). Anything here resolves as if it were
already in `~/.m2`, on any machine, online or offline.

## What is vendored, and why

| Artifact | Why it is here |
|---|---|
| `com.humanfactor.emf:emf-codegen-maven-plugin:4.2.3-SNAPSHOT` (jar + pom) | `vellum-sdk-emf-sample-editor` runs it in `generate-sources` on **every** ordinary build; that module exists to prove the EMF generator emits the Editor tier from a plain JDK build, and `ExtendedLibraryEditorGenerationTest` asserts what it produced. `repository-rcp/emf-codegen`'s `-Pemf-regen` runs it to regenerate the Vellum-aware editor from the genmodel's template directory, and that module's `RegeneratingTheSampleChangesNothingTest` runs its engine. |
| `com.humanfactor.emf:emodel-parent:4.2.3-SNAPSHOT` (pom only) | The plugin's pom inherits its EMF version pins from it, so the plugin does not resolve without it. |

**Built from** Cambium at `ca54028`, the head of its default branch when vendored (2026-11-24): 4.2.3 plus
- the `generatorAdapterFactories`/`generatorClasspath` parameters (`da9eea66`);
- `uriMappings` as a `Properties`, so a URI can be written (`813b05e7`);
- the refusal of a genmodel with `dynamicTemplates` outside Eclipse, `ignoreDynamicTemplates` to generate from the
  precompiled templates instead, and a failure on any empty generated file (`665646e5`);
- in place of that refusal, the headless compiling of a genmodel's dynamic templates, as Eclipse compiles them, with
  `ignoreDynamicTemplates` kept (`1a72d21`);
- a `forceOverwrite` that takes effect, where EMF used to overwrite it with the genmodel's value (`ca54028`).

Across those five builds only the jar has changed; both poms are byte-identical to the `da9eea66` build's. Cambium's head and this copy are the same commit now, but nothing keeps them so, which is why the
vendored copy, not Cambium's head, is what the build resolves. Replaced `4.2.0-SNAPSHOT`, whose plugin pom differed only in its version and whose EMF pins
(codegen.ecore 2.43.0 and the rest) are the same.

Both come from a sibling project, `com.humanfactor.emf:emodel`, which is published to no remote this build can
reach and whose source is not in this repository. Before this directory existed, the full reactor built **only on
a machine that had run `mvn install` in that sibling project**:

```
[ERROR] Plugin com.humanfactor.emf:emf-codegen-maven-plugin:4.2.0-SNAPSHOT or one of its
[ERROR] dependencies could not be resolved: Could not find artifact
[ERROR] com.humanfactor.emf:emf-codegen-maven-plugin:jar:4.2.0-SNAPSHOT
```

That is reproducible in one command — move `~/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin` aside
and run `mvn -o -DskipTests install`. It is how this was found: the CI flake-hunt soak could not run the full
reactor and had to be narrowed to one module, and the same ceiling applied to every clean-machine build.

## The cost, stated plainly

**These are binaries whose source is not in this repository**, so they cannot be rebuilt from here — the tree is
now reproducible on any machine, and the plugin inside it is not. That is a real trade and it is the reason the
files are byte-identical copies of what the sibling project installs: nothing is hand-derived, so there is no
second, subtly-different definition of the plugin that could drift from the real one. `VendoredPluginTest` pins
their SHA-256s, so a swap is a failing build rather than a surprise.

The better end state is the sibling project publishing to a remote this build can reach, or its source living
here as a module. Either would retire this directory.

## Refreshing after a plugin change

Rebuild the sibling project, then copy the installed artifacts and re-pin the hashes:

```sh
V=4.2.3-SNAPSHOT
M=~/.m2/repository/com/humanfactor/emf
D=third-party/m2/com/humanfactor/emf
cp $M/emf-codegen-maven-plugin/$V/emf-codegen-maven-plugin-$V.{jar,pom} $D/emf-codegen-maven-plugin/$V/
cp $M/emodel-parent/$V/emodel-parent-$V.pom                             $D/emodel-parent/$V/
sha256sum $D/*/$V/*   # paste into VendoredPluginTest
```

Then verify the way the defect was found, not by assuming: hide the originals and build offline.

```sh
mv ~/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin{,.hidden}
mv ~/.m2/repository/com/humanfactor/emf/emodel-parent{,.hidden}
mvn -o -B -DskipTests clean install     # must succeed
mv ~/.m2/repository/com/humanfactor/emf/emf-codegen-maven-plugin{.hidden,}
mv ~/.m2/repository/com/humanfactor/emf/emodel-parent{.hidden,}
```

## Adding something else here

Don't, unless it has the same shape: a *build-time* artifact, needed by an ordinary build, available from no
remote. Vendored runtime dependencies are a different and worse problem — they ship to users, and the supply-chain
workflow's SBOM would describe something no one can audit. Everything a consumer links against belongs on a real
remote.
