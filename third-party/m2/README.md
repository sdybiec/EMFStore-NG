# `third-party/m2` — vendored build plugins

A Maven repository layout checked into this tree, wired in by [`.mvn/maven.config`](../../.mvn/maven.config) as a
read-only local-repository *tail* (`maven.repo.local.tail`, Maven 3.9+). Anything here resolves as if it were
already in `~/.m2`, on any machine, online or offline.

## What is vendored, and why

| Artifact | Why it is here |
|---|---|
| `com.humanfactor.modelforge:modelforge-maven-plugin:1.0.3` (jar + pom) | `vellum-sdk-emf-sample-editor` runs it in `generate-sources` on **every** ordinary build; that module exists to prove the EMF generator emits the Editor tier from a plain JDK build, and `ExtendedLibraryEditorGenerationTest` asserts what it produced. `repository-rcp/emf-codegen`'s `-Pemf-regen` runs it to regenerate the Vellum-aware editor from the genmodel's template directory. |
| `com.humanfactor.modelforge:modelforge-core:1.0.3` (jar + pom) | The generation engine, a plain jar from 1.0.1 on. The plugin depends on it, and `repository-rcp/emf-codegen`'s `RegeneratingTheSampleChangesNothingTest` runs it directly. |
| `com.humanfactor.modelforge:modelforge-parent:1.0.3` (pom only) | Both poms inherit from it. It pins the generator's EMF train and, from 1.0.2, the whole Eclipse platform under it, so neither resolves without it. |

**Where the bytes come from.** The two jars are the assets ModelForge's CI attached to its
[`v1.0.3` release](https://github.com/sdybiec/ModelForge/releases/tag/v1.0.3) (tag `ec5cd6d`), each matching the
SHA-256 digest GitHub records for it. The release page's download links answered 404 here, so they were fetched,
authenticated, from the API's asset URLs. The three poms are not attached, so they are the `.flattened-pom.xml` files a
`mvn -Prelease package` of the tag installs, with `${revision}` resolved to `1.0.3`. That build ran ModelForge's 20
tests. Its own jars hold the same entries as the release's, and differ only in what the JDK writes: the release was
built with JDK 17 and this build with 21, the manifests say so, and `javap -p` of every class that differs shows the
same members.

ModelForge is the plugin that used to be Cambium's `com.humanfactor.emf:emf-codegen-maven-plugin`, moved to a
project of its own. Its 1.0.0 was the build this directory held before, `4.2.3-SNAPSHOT` from Cambium `ca54028`,
under new coordinates: the same classes, mojo signatures, parameters and EMF runtime. What changed then was the group
and artifact ids, the goal prefix (`modelforge:` for `emf-codegen:`) and the Java package
(`com.humanfactor.modelforge` for `com.humanfactor.emf.codegen.maven`). Since 1.0.0:
- 1.0.1 split the engine (`GenerationEngine`, `IsolatedGeneration`, `GenerationException`) into `modelforge-core`
  and made `IsolatedGeneration` public. That is the whole API change; the mojos' members are as they were;
- 1.0.2 pinned the platform, JDT, OSGi and JNA artifacts under the generator, at the versions they already
  resolved to;
- 1.0.3 added publishing to Maven Central, but nothing is there yet (searched for the group, 2026-11-29: none).

The plugin's dependency list is 1.0.0's, artifact for artifact and version for version, plus `modelforge-core`.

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

**These are binaries whose source is not in this repository.** The source is public, at a tag, but the build is
not byte-reproducible: ModelForge sets no `project.build.outputTimestamp`, so a rebuild of a tag gives jars with
different hashes, while the poms' hashes hold. So the jars are the release's copies, not something the tag
reproduces bit for bit. `VendoredPluginTest` pins all five SHA-256s, so a swap is a failing build rather than a
surprise.

The better end state is a remote this build can read without a token, which Maven Central would be once ModelForge
publishes there. That would retire this directory.

## Refreshing after a ModelForge release

Fetch the release's two jars, build the tag for its three poms, and re-pin the hashes:

```sh
V=1.0.4
# authenticated: here the release page's links answered 404. gh does this; so does
#   curl -L -H 'Accept: application/octet-stream' https://api.github.com/repos/sdybiec/ModelForge/releases/assets/<id>
gh release download v$V -R sdybiec/ModelForge -p "modelforge-core-$V.jar" -p "modelforge-maven-plugin-$V.jar" -D /tmp/mf
git clone --depth 1 --branch v$V https://github.com/sdybiec/ModelForge.git /tmp/modelforge
mvn -f /tmp/modelforge/pom.xml -Prelease package
D=third-party/m2/com/humanfactor/modelforge
mkdir -p $D/modelforge-parent/$V $D/modelforge-core/$V $D/modelforge-maven-plugin/$V
cp /tmp/modelforge/.flattened-pom.xml                         $D/modelforge-parent/$V/modelforge-parent-$V.pom
cp /tmp/mf/modelforge-core-$V.jar                             $D/modelforge-core/$V/
cp /tmp/modelforge/modelforge-core/.flattened-pom.xml         $D/modelforge-core/$V/modelforge-core-$V.pom
cp /tmp/mf/modelforge-maven-plugin-$V.jar                     $D/modelforge-maven-plugin/$V/
cp /tmp/modelforge/modelforge-maven-plugin/.flattened-pom.xml $D/modelforge-maven-plugin/$V/modelforge-maven-plugin-$V.pom
sha256sum $D/*/$V/*   # compare the jars with the release's digests, then paste into VendoredPluginTest
```

Then bump `<version>` wherever ModelForge is named: the three sample-tier poms and `repository-rcp/emf-codegen`,
twice there, the plugin and `modelforge-core`. Remove the old version's directories.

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
