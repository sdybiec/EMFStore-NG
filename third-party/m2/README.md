# `third-party/m2` — vendored build plugins

A Maven repository layout checked into this tree, wired in by [`.mvn/maven.config`](../../.mvn/maven.config) as a
read-only local-repository *tail* (`maven.repo.local.tail`, Maven 3.9+). Anything here resolves as if it were
already in `~/.m2`, on any machine, online or offline.

## What is vendored, and why

| Artifact | Why it is here |
|---|---|
| `com.humanfactor.modelforge:modelforge-maven-plugin:1.0.0` (jar + pom) | `vellum-sdk-emf-sample-editor` runs it in `generate-sources` on **every** ordinary build; that module exists to prove the EMF generator emits the Editor tier from a plain JDK build, and `ExtendedLibraryEditorGenerationTest` asserts what it produced. `repository-rcp/emf-codegen`'s `-Pemf-regen` runs it to regenerate the Vellum-aware editor from the genmodel's template directory, and that module's `RegeneratingTheSampleChangesNothingTest` runs its engine. |

**Built from** [ModelForge](https://github.com/sdybiec/ModelForge) at its `v1.0.0` tag (`16dde07`), with
`mvn -Prelease package`, which ran its 20 tests. The pom is the one that build installs, `.flattened-pom.xml`, with
`${revision}` resolved to `1.0.0`. It has no parent, so nothing else is needed for it to resolve.

ModelForge is the plugin that used to be Cambium's `com.humanfactor.emf:emf-codegen-maven-plugin`, moved to a
project of its own. Its 1.0.0 is the build this directory held before, `4.2.3-SNAPSHOT` from Cambium `ca54028`, under
new coordinates: the same classes, the same mojo signatures and parameters, and the same EMF runtime. What changed
is the group and artifact ids, the goal prefix (`modelforge:` for `emf-codegen:`) and the Java package
(`com.humanfactor.modelforge` for `com.humanfactor.emf.codegen.maven`). It replaced that build and the
`emodel-parent` pom it inherited from.

Why still vendored: ModelForge publishes to GitHub Packages, which needs a token even to read. Every build here
would need one, CI included, and today none does.

Before this directory existed, the full reactor built **only on a machine that had run `mvn install` in the
project that held the plugin**:

```
[ERROR] Plugin com.humanfactor.emf:emf-codegen-maven-plugin:4.2.0-SNAPSHOT or one of its
[ERROR] dependencies could not be resolved: Could not find artifact
[ERROR] com.humanfactor.emf:emf-codegen-maven-plugin:jar:4.2.0-SNAPSHOT
```

That is reproducible in one command: move the plugin's directory in `~/.m2/repository` aside, and this directory
with it, and run `mvn -o -DskipTests install`. It is how this was found: the CI flake-hunt soak could not run the
full reactor and had to be narrowed to one module, and the same ceiling applied to every clean-machine build.

## The cost, stated plainly

**This is a binary whose source is not in this repository.** The source is public, at a tag, but the build is not
byte-reproducible: ModelForge sets no `project.build.outputTimestamp`, so a rebuild of `v1.0.0` here gave a jar with a
different hash, while the pom's hash held. So the jar is the reviewed copy, not something the tag reproduces bit for
bit. `VendoredPluginTest` pins both SHA-256s, so a swap is a failing build rather than a surprise.

The better end state is a remote this build can read without a token, or the plugin's source as a module here.
Either would retire this directory.

## Refreshing after a ModelForge release

Build the release tag, copy the jar and the flattened pom, and re-pin the hashes:

```sh
V=1.0.1
git clone --depth 1 --branch v$V https://github.com/sdybiec/ModelForge.git /tmp/modelforge
mvn -f /tmp/modelforge/pom.xml -Prelease package
D=third-party/m2/com/humanfactor/modelforge/modelforge-maven-plugin/$V
mkdir -p $D
cp /tmp/modelforge/target/modelforge-maven-plugin-$V.jar $D/
cp /tmp/modelforge/.flattened-pom.xml                    $D/modelforge-maven-plugin-$V.pom
sha256sum $D/*   # paste into VendoredPluginTest
```

Then bump `<version>` wherever the plugin is named: the three sample-tier poms and `repository-rcp/emf-codegen`,
twice there, as plugin and as test dependency. Remove the old version's directory.

Then verify the way the defect was found, not by assuming: make sure `~/.m2` does not have it, and build offline.

```sh
mv ~/.m2/repository/com/humanfactor/modelforge{,.hidden} 2>/dev/null
mvn -o -B -DskipTests clean install     # must succeed
mv ~/.m2/repository/com/humanfactor/modelforge{.hidden,} 2>/dev/null
```

## Adding something else here

Don't, unless it has the same shape: a *build-time* artifact, needed by an ordinary build, available from no
remote. Vendored runtime dependencies are a different and worse problem — they ship to users, and the supply-chain
workflow's SBOM would describe something no one can audit. Everything a consumer links against belongs on a real
remote.
