# Design note — A Vellum-aware generated EMF editor, and the JET templates that generate one

**Status:** partly built — phases 0 to 6 are done: the workbench gaps (`24ede537`), the contract test and the
hand-edited sample (`b73a7f50`), the templates (`ddd93cca`), the plugin parameter and the regenerated sample
(`02fd51ca`, with Cambium's `da9eea66`), the documents a metamodel owner follows (`12758f75`), and the proposal
to EMF (`ed7f7ecd`), filed as [EMF #120](https://github.com/eclipse-emf/org.eclipse.emf/issues/120). What keeps this short of built is outside the repository:
EMF taking the hooks. (Cambium has the plugin change on its default branch since 2026-11-21.) Written on 2026-11-21
against EMF codegen **2.43**, the version `repository-rcp/emf-codegen` pins. Every template fact below was checked
in that jar, not recalled.

**The plugin has moved (2026-11-28).** Cambium's `emf-codegen-maven-plugin` is now its own project,
[ModelForge](https://github.com/sdybiec/ModelForge): `com.humanfactor.modelforge:modelforge-maven-plugin`, goals
`modelforge:generate` and `modelforge:generate-all`, package `com.humanfactor.modelforge`. Its `1.0.0` held every
Cambium change this note names, under those coordinates with the same parameters. This repository uses `1.0.5`
from Maven Central, the same generator with its engine in a separate `modelforge-core` jar. The Cambium commits below are that plugin's history, and are left as written.

## Where it stands

The Vellum Workbench opens a metamodel's generated EMF editor on a `vellum:` URI (`vellum-rcp-emf-onboarding.md`
§4.2) and does most of the work from outside it:
- the global `vellum:` resource factory loads the live model;
- `ModelEditorOpener` binds the editor's command stack to the recorder, and refuses an editor whose stack cannot
  record correctly, opening the model in the reflective editor instead;
- `keepClean` marks the stack saved after every command;
- `LiveModels` keeps one kind of editor on a model at a time;
- presence works through the selection service and `IViewerProvider`;
- `EditorsOfRemovedProjects` closes the editors of a removed project.

Four changes cannot be made from outside, and `EXTLibraryEditor` carries them as hand edits that JMerge preserves:

| Where | Change | Why it cannot be done from outside |
|---|---|---|
| `Editor.initializeEditingDomain` (`@generated NOT`) | `new VellumCommandStack()` | The editor builds its stack here and exposes no setter. A plain stack cannot say when a user action begins or ends, so the opener refuses it (`UnsupportedCommandStackException`). |
| `Editor.initializeEditingDomain` (`@generated NOT`) | `VellumReflectiveItemProviderAdapterFactory` | EMF's `EcoreEList.contains` crashes on feature-map rows of types with no generated item providers. |
| `ActionBarContributor.createUndoAction` (`@generated NOT`) | returns `VellumUndoAction` | Undo must say which of its three outcomes it will have. |
| `MANIFEST.MF` (committed, not regenerated) | `Require-Bundle: com.humanfactor.emf.repository-clientkit-emf, com.vellum.emf.ui` | The above need them. Neither bundle needs the Vellum workbench. |

A metamodel owner who wants their generated editor to work in Vellum has to make these edits by hand today, and
learns about the first one from the refusal message.

## The goal

A metamodel owner sets one switch on their genmodel and regenerates. The editor that comes out:
- is accepted by `ModelEditorOpener` without hand edits;
- is correct about saving even in a host without the Vellum workbench;
- generates a plain EMF editor, byte-identical to today's, when the switch is off.

## The plan

Each phase has its own check, and each check is falsified before it is believed.

### Phase 0 — the workbench-side gaps (done, `24ede537`)

Found while answering how to make the editor Vellum-aware, and fixed where they belong, in the workbench:
- **Save As.** It was enabled for a generated editor on a `vellum:` model and would have re-pointed the live model at
  a file. Measured reachable through Quick Access. `NoSaveAsForVellumModels` is a handler that wins only while such
  an input is active, and is never enabled.
- **Link with Editor.** The Model Explorer followed only `WorkspaceViewEditor`s. `EditorProjects` now resolves a
  generated editor's project from its `vellum:` URI.

Pinned by `AGeneratedEditorIsTreatedAsAVellumEditorTest`.

### Phase 1 — write the contract down as a test (done, `b73a7f50`)

Before generating anything, state what "Vellum-aware" means as a check any editor can be run against: a
`VellumEditorContract` in the shape of the testkit's existing `MetamodelBindingContract`. Given an editor id and a
provisioned model, it opens the editor on a `vellum:` model and asserts:
1. the editing domain's command stack is a `VellumCommandStack`;
2. the editor's adapter factory adapts an `EObject` of a type with no generated item provider to a
   `VellumReflectiveItemProviderAdapterFactory` provider;
3. the action-bar contributor's undo action is a `VellumUndoAction`;
4. after an edit, `isDirty()` is false;
5. `isSaveAsAllowed()` is false on the `vellum:` input;
6. it offers its tree through `IViewerProvider`.

Against today's `EXTLibraryEditor`, items 1–3 and 6 pass. Item 4 passes only because `keepClean` does it from
outside, so the contract runs with `keepClean` off to see the editor's own answer. Item 5 fails: the editor still
allows Save As, and phase 0's handler disables the command, not the editor. Those two failures are what phase 2
fixes. Each passing item is falsified once by removing its hand edit.

*Check:* the contract runs in the workbench suite against `EXTLibraryEditor`.

**As built.** `VellumEditorContract.violations(IEditorPart)` in the workbench test bundle, run by
`TheGeneratedEditorKeepsTheVellumContractTest`, which opens the editor directly on a `vellum:` input so that
`keepClean` is not in the way. Before phase 2 it reported items 4 and 5, exactly as predicted. Each item was then
falsified by breaking its hand edit, and each was reported by name.

### Phase 2 — make the sample editor what the template will generate (done, `b73a7f50`)

Hand-edit `EXTLibraryEditor` to the exact shape the template will emit, so phase 4 has a target to diff against:
- `isDirty()` answers false for a `vellum:` input;
- `doSave` does nothing for a `vellum:` input;
- `isSaveAsAllowed()` answers false for a `vellum:` input.

These need the scheme without the workbench. `VellumModelUri` lives in `com.vellum.workbench.emf`, so a
`VellumUris.isVellum(URI)` goes into `repository-clientkit-emf`, which the editor already requires, and
`VellumModelUri` uses it.

*Check:* the phase 1 contract passes in full. `keepClean` stays for third-party editors that are not yet
template-generated, and the contract test runs with it disabled, to show the editor no longer needs it.

**As built.** `isVellumModel()` asks `VellumUris.isVellum(EditUIUtil.getURI(getEditorInput()))`. The contract
passes in full. Phase 0's test, whose premise had been "the editor allows Save As", now checks that the Save As
handler wins by evaluating its `activeWhen` instead, since the editor no longer allows it.

### Phase 3 — the templates (done, `ddd93cca`)

The facts that shape this, from the 2.43 jar:
- `Editor.javajet` has exactly one hook: `Editor/addItemProviderFactories.{override,insert}.javajetinc`.
- `ActionBarContributor.javajet` and `manifest.mfjet` have none.
- EMF's `ReflectiveItemProviderAdapterFactory` line is generated *after* that hook, so the hook can put Vellum's
  factory ahead of it but cannot remove it. It doesn't need to: Vellum's extends it and, coming first, wins.
- With live validation on (`GenDecoration.LIVE`), the template generates an anonymous `BasicCommandStack` subclass
  that cancels validation before each command. A Vellum template must make that subclass extend
  `VellumCommandStack`, or live validation is lost.

The templates go in a new directory, `repository-rcp/emf-codegen/templates/`:

| File | Kind | Content |
|---|---|---|
| `editor/Editor/addItemProviderFactories.insert.javajetinc` | **new include**, no copy | adds `VellumReflectiveItemProviderAdapterFactory` |
| `editor/Editor.javajet` | **copy of 2.43**, plus hook lines | include points around the command-stack construction (both branches), `isDirty`, `doSave` and `isSaveAsAllowed` |
| `editor/Editor/createCommandStack.override.javajetinc` | new include | `VellumCommandStack`, keeping the live-validation subclass |
| `editor/Editor/saveSemantics.override.javajetinc` | new include | the three save methods of phase 2 |
| `editor/ActionBarContributor.javajet` | copy, plus one hook | an include point for extra methods |
| `editor/ActionBarContributor/createUndoAction.insert.javajetinc` | new include | `createUndoAction()` returning `VellumUndoAction` |
| `editor/manifest.mfjet` | copy, plus one hook | the two required bundles |

**Keep the copies' difference from EMF to hook lines only.** All Vellum code goes into the include files. A copy
then differs from upstream by a handful of `<%@ include … fail="silent"%>` lines, which is easy to re-sync and is
exactly the change to propose to EMF (phase 7).

**The switch.** A `GenAnnotation` on the GenModel, source `http://humanfactor.com/vellum/codegen`, detail
`editor=vellum`. Each include starts with `genModel.getGenAnnotation(…)`; without the annotation it emits nothing,
so the copies generate EMF's editor unchanged.

**A drift guard.** A test holds the 2.43 originals' hashes, or a patch of the hook lines, and fails if the copies
differ from upstream by anything else. An EMF upgrade then forces a deliberate re-sync instead of silently freezing
2.43's editor.

*Check:* generate `EXTLibraryEditor` with the switch **off**; the output must be byte-identical to plain EMF 2.43
output.

**As built**, in `repository-rcp/emf-codegen`. The design above held, with four changes:
- **More hooks, all overrides or inserts of whole lines.** Eleven include files, not four: one per place the editor
  changes, so each copy differs from EMF's by single lines only. One is `vellum/switch.jetinc`, included right after
  each template declares `genModel`, which sets `vellumEditor` once. The others read it.
- **EMF's reflective factory is replaced, not preceded.** An override around EMF's line, and a second one around its
  import, generate exactly the phase 2 editor and leave no unused import behind.
- **The manifest overrides EMF's `Require-Bundle` block**, adding the two bundles without `visibility:=reexport`,
  which is the sample's committed manifest byte for byte.
- **The templates are precompiled, and that is phase 4's answer** (below). `TemplateCompiler` compiles them with
  `JETCompiler`, and the Java is committed. `VellumGeneratorAdapterFactory`'s two adapters put that Java in place of
  EMF's three classes.

Checked by `mvn -f repository-rcp/emf-codegen/pom.xml verify`, which is not in any reactor:
- **switch off:** every file of the generated editor plug-in is byte-identical to EMF's. The same holds with live
  validation on, and with the annotation set to a value other than `vellum`;
- **switch on:** the sample's hand-edited `EXTLibraryEditor` and `EXTLibraryActionBarContributor`, member for member
  with comments set aside, and its `MANIFEST.MF` byte for byte. With live validation, the cancelling subclass extends
  `VellumCommandStack`;
- the committed Java is what the templates compile to now;
- the originals recorded in `templates/UPSTREAM.sha256` are the EMF jar's.

The drift guard is in CI instead: `TheEditorTemplatesAreEmfsPlusHooksTest` in the integration module strips the
hooks from each copy and compares the result with the recorded hash. It also checks that every include file is named
by a hook. Each of these checks was falsified once, ten injections in all, and each injection was caught by the
check meant to catch it and by no other.

### Phase 4 — run the templates, in the IDE and headless (done, `02fd51ca`)

**In the Eclipse IDE**, nothing more is needed. Set `dynamicTemplates="true"` and
`templateDirectory="/<project>/templates"` on the genmodel; EMF compiles the templates as it generates.

**Headless, as this repository regenerates**, it is not that simple:
- **EMF never compiles a genmodel's templates headless.** `JETEmitter.initialize` compiles a template only when
  `EMFPlugin.IS_ECLIPSE_RUNNING`. What happens instead depends on the genmodel's `dynamicTemplates`, and this
  paragraph first got the second case wrong:
  - **Off:** `templateDirectory` is ignored and EMF's own precompiled classes generate, without a message. That is
    what the phase 3 experiment ran, and it generalised from it.
  - **On:** EMF copies the attribute into the generator's options, which then skip the precompiled classes too, and
    every template generates an empty string. Measured on 2026-11-24 through the plugin: 8 of the editor plug-in's
    10 files came out empty, and in place, JMerge emptied the committed 59,448-byte editor to 5,825 bytes of package
    line, imports and comment, with BUILD SUCCESS. Our own factory does the same, since it inherits the copying.
    Cambium `665646e5` refused such a genmodel before writing anything, unless `ignoreDynamicTemplates` was set, and
    fails any run that writes an empty file. From `1a72d21` it compiles the templates instead (see the end of this
    phase). Drafted for EMF, with a reproduction and a ten-line fix that makes
    `JETEmitter.generate` throw instead of returning `""`:
    [`docs/upstream/emf-headless-dynamic-templates/`](../upstream/emf-headless-dynamic-templates/ISSUE.md).
- `emf-codegen-maven-plugin` (in the EMF-Model-Evolution project) has **no template parameter**. It registers EMF's
  own generator adapter factories itself. Its `uriMappings` was a map keyed by element name, so it could not
  express a `platform:/` URI either. (Since fixed in Cambium `813b05e7`: it is a `Properties` now, and the
  build vendored here includes it.)

So the route is the one phase 3 built, which uses only what 2.43 exposes:
1. Compile the templates to Java with `org.eclipse.emf.codegen.jet.JETCompiler` (in `codegen` 2.27), with EMF's
   base templates on the include path so `Header.javajetinc` resolves. **Done**, with one obstacle: `JETCompiler`
   validates the `jet` directive's package and class through JDT, and JDT checks each name against the Eclipse
   workspace, which headless throws "Workspace is already closed or not ready yet". `TemplateCompiler` withholds the
   two attributes from the directive and sets them on the skeleton after parsing. Drafted for EMF, with a
   reproduction and a fix that validates the names without the workspace and words the problem without the plug-in:
   [`docs/upstream/emf-jetcompiler-headless/`](../upstream/emf-jetcompiler-headless/ISSUE.md).
2. Subclass the generator adapters and override `getJETEmitterDescriptors()`. In `GenPackageGeneratorAdapter`,
   replace `EDITOR_ID` (9) and `ACTION_BAR_CONTRIBUTOR_ID` (11); in `GenModelGeneratorAdapter`, replace
   `EDITOR_MANIFEST_MF_ID` (11). Each points at the precompiled classes, which load through the adapter's class
   loader. **Done**: `setStaticTemplateClass` loads them through `getClass().getClassLoader()`, the subclass's.
3. Register a generator-adapter factory for those adapters. **Done**: `VellumGeneratorAdapterFactory.DESCRIPTOR`,
   registered for the GenModel package. Phase 3's tests generate through it, the way the plugin's engine does.
4. **A change in `emf-codegen-maven-plugin`. Done**, in Cambium (`da9eea66`, pushed on the branch
   `claude/emf-codegen-adapter-factories` and fast-forwarded onto Cambium's default branch), and vendored here as
   `4.2.3-SNAPSHOT`. Two parameters, on `generate` and `generate-all`:
   `generatorAdapterFactories` names factories registered for the GenModel package *in place of* EMF's, and
   `generatorClasspath` names jars or class directories they load from, besides the plugin's dependencies. So
   `repository-rcp/emf-codegen` regenerates through the factory it compiles itself, at `process-classes`, with
   nothing to install first. Cambium's `CodegenAdapterFactoryJourneyTest` covers the parameters. Its first run
   caught a defect in the change: a factory extending EMF's inherits EMF's `DESCRIPTOR`, which `getField` found, so
   the named factory was silently replaced by EMF's. Only a `DESCRIPTOR` the class declares itself now counts.

In the IDE the precompiled classes are not needed. The include files are self-contained: they read only `genModel`,
and the switch they share is itself one of them.

*Check:* the headless run with the switch **on** regenerates `EXTLibraryEditor`, and it equals phase 2's
hand-edited editor except for comments. Phase 3 already makes that comparison through `Generator` directly. What this
phase adds is the plugin, which is the only route that writes into the bundles in place, through JMerge.

**As built.** `mvn -f repository-rcp/emf-codegen/pom.xml -Pemf-regen process-classes`. Before the sample was
retagged, the plugin route left the hand-edited editor's code unchanged, as JMerge should. After retagging (phase 5),
it changed only three javadoc lines the templates own. The vendored plugin moved from `4.2.0-SNAPSHOT`, whose pom
differed only in its version and whose EMF pins are the same, and that was checked: the plain-Maven editor tier
regenerates byte-identical on it, and the model and edit tiers regenerate in place with no change.

**One trap found on the way.** `tools/setup.sh` and the web session's start hook installed the plugin from Cambium's
default branch whenever `~/.m2` lacked it. `~/.m2` is searched before the vendored tail, so that build would shadow
the pinned one, and when this was found Cambium's default branch had no `generatorAdapterFactories` (it has since
2026-11-21, but any later Cambium change can make the two differ again). Maven only *warns* about
an unknown parameter, so the regen would quietly have generated EMF's editor, and through JMerge, removed the
editor's Vellum members. Both now leave a vendored version alone.

**Then the plugin learned to compile them (Cambium `1a72d21`), and the regen moved to the template directory.** The
plugin now does headless what `JETEmitter` does in the IDE. A `Generator` subclass sees each adapter before it
generates. For each one it compiles the adapter's own template path with `JETCompiler`, and the Java with javac, or
with ECJ on a JRE. It fills the adapter's emitter cache, then turns the generator's `dynamicTemplates` option off,
which is what keeps that cache. Icons and merge rules come from the directory too. Everything is compiled before
anything is written. Cambium's journey test holds it to the precompiled classes byte for byte, across all four
project types, and nine injected breakages were each caught.

So `extlibrary.genmodel` now says what the IDE route says, `dynamicTemplates="true"` with
`templateDirectory="/emf-codegen/templates"`, and `-Pemf-regen` maps `/emf-codegen/` to the module and drops the
factory. One genmodel then means the same thing in the IDE and in Maven. Measured through real Maven before the
switch, on a copy of the sample:
- **In place, MODEL, EDIT and EDITOR:** every Java file came out unchanged.
- **The control, without `templateDirectory`:** the editor came out at 58,551 bytes, without the Vellum command
  stack.
- **Fresh, EDITOR only:** byte-identical to a fresh generation through the Vellum factory, all four files.

The precompiled classes and the factory stay, as the route for a build that takes the templates as a library.
`TheSwitchOnGeneratesTheSampleEditorTest` holds that route to the sample. `RegeneratingTheSampleChangesNothingTest`
now runs the plugin's own engine on the genmodel as committed, for all three tiers in place, which is exactly what
`-Pemf-regen` runs.

### Phase 5 — regenerate the sample from the templates (done, `02fd51ca`)

- Turn the switch on in `extlibrary.genmodel`.
- Regenerate.
- Change the five `@generated NOT` tags to `@generated`, so the template owns them from now on.

*Check:* the diff against phase 2 is empty apart from comments and tags. The full workbench suite and the phase 1
contract pass on generated code. Remove each include in turn and watch the contract fail on its item.

**As built.** Six members, not five: `createUndoAction` is the sixth. The diff against phase 2 is comment lines
only: three first lines of javadoc the templates own, and user-doc text saying the code is now generated. The model
and edit bundles did not change.

**Checked:**
- `RegeneratingTheSampleChangesNothingTest` regenerates the editor bundle in place over a copy, JMerge included, and
  requires every Java file back byte for byte. Before the regeneration it named exactly the editor and its
  contributor; after, it passed.
- Five includes broken at once (the command stack, the reflective factory, Undo, `isDirty`, Save As), the templates
  recompiled, and the sample regenerated through the plugin. The contract, run on that generated editor, named
  items 1 to 5, one per include. JMerge removed `createUndoAction` outright, as it should for a `@generated` member
  the templates no longer emit. Reverted from `HEAD`.

### Phase 6 — documents a metamodel owner can follow (done)

- **`vellum-rcp-emf-onboarding.md` §4.2:** the generated editor is template-generated, not hand-edited.
- **A short guide**, "make your generated editor Vellum-aware":
  - the annotation;
  - the template directory, for the IDE;
  - the generator-adapter factory, for headless builds;
  - the two required bundles;
  - the contract test to run.
- **`UnsupportedCommandStackException`'s message:** point at the guide instead of describing the hand edit.

**As built.** The guide is [`docs/vellum-generated-editor-guide.md`](../vellum-generated-editor-guide.md), indexed in
`docs/README.md`. Two of its routes were run as written rather than described:
- **Headless, as a metamodel owner outside this repository would.** A separate project, with the factory installed
  from `repository-rcp/emf-codegen` and named as a plugin dependency, generated the sample's editor with
  `VellumCommandStack` and `VellumUndoAction`. It also worked without the EMF exclusion the guide recommends, so the
  guide calls that a precaution, not a requirement.
- **The wrong plugin.** The same project on the previous plugin build (`4.2.0-SNAPSHOT`, restored from git into a
  throwaway repository) printed `Parameter 'generatorAdapterFactories' is unknown`, succeeded, and generated EMF's
  editor. The guide quotes that line from that run.

The IDE route (`dynamicTemplates` and `templateDirectory`) is EMF's own feature, and the guide says plainly that
nothing here has run it. The contract is a package-private test fixture in the workbench test bundle, so the guide
tells a metamodel owner to copy the sample's contract test beside it, and does not offer the fixture as API.

### Phase 7 — offer EMF the hooks (filed as EMF #120)

Propose the hook lines from phase 3 to EMF, the same way as the `EcoreEList.contains` report in
`docs/upstream/emf-ecoreelist-contains/`:
- a command-stack override include in `Editor.javajet`;
- save-semantics includes;
- an insert point in `ActionBarContributor.javajet`.

If accepted, the copies of `Editor.javajet` and `ActionBarContributor.javajet` disappear, and only include files
remain.

**As built**, in [`docs/upstream/emf-editor-template-hooks/`](../upstream/emf-editor-template-hooks/ISSUE.md):
- `ISSUE.md`, a ready-to-file body;
- `editor-template-hooks.patch` against EMF master: fifteen added lines and two changed ones;
- `example/`, the include files that make this repository's editor with the hooks and no template copy.

The hooks are not phase 3's hook lines verbatim, since a patch to EMF may change EMF's own lines and a copy here may
not:
- **The command stack** is named once, in `_CommandStack`, and an insert changes it. That covers both constructions,
  plain and live-validation, with one hook where phase 3 needed two overrides.
- **The reflective factory and its import** have separate overrides. A first draft took the import from the import
  manager inside the factory's override. The byte check refused it: computed imports land in their own block, after
  the template's literal ones, so everyone's output would have changed.
- **`isDirty` and `doSave`** get inserts at the start of their bodies. **`isSaveAsAllowed`** gets an override of the
  whole method, comment included.
- **Members inserts** go at the end of the editor and of the contributor, where phase 3 placed `isVellumModel` after
  `isDirty`.
- **No manifest hook.** EMF's `editorPluginVariables` already adds editor bundles, re-exported. That was measured.

**Checked**, by `TheProposedUpstreamHooksTest` in `repository-rcp/emf-codegen`. It applies the patch strictly to
EMF 2.43's templates, compiles them and generates through them:
- **Neutral:** with no include file, the editor plug-in is EMF's byte for byte, with and without live validation.
- **Sufficient:** with only `example/`, it is the sample's editor and contributor, member for member. With live
  validation, the cancelling subclass extends `VellumCommandStack`.

Five breakages were each caught by the check meant for them:
- a changed default in the patch;
- a missing example include;
- the missing import override;
- a context line that no longer matches;
- the live construction left on `BasicCommandStack`.

**Filed** by the user as [EMF #120](https://github.com/eclipse-emf/org.eclipse.emf/issues/120) on 2026-11-24, from the paste-ready text, before its related
section was corrected. That section said a headless genmodel's dynamic templates fall back to EMF's precompiled
classes, which holds only with `dynamicTemplates` off; with it on, they generate nothing (see phase 4). A correcting
comment for #120 is drafted; until it is posted, `ISSUE.md` here is the accurate text.

**Then a pull request**, at the EMF owner's request: the branch `editor-template-hooks` (`8c9ab677`) on the user's
fork of EMF, one commit on master `b940729b`. It carries the patch and also `Editor.java` and `ActionBarContributor.java`
regenerated, since EMF commits the Java its templates compile to. Compiling master's templates outside Eclipse
reproduces EMF's committed classes byte for byte, so the regenerated ones are what EMF's own builder would write. With
the regenerated classes, the Extended Library example's editor plug-in generates byte-identical to master's, plain and
with live validation. Opened by the user as EMF #123. The two headless bugs went the same way: the empty output
is issue #122 and pull request #124, `JETCompiler` outside Eclipse issue #121 and pull request #125.

## Order, and what each step depends on

```
0 ─ 1 contract ─ 2 sample by hand ─ 3 templates ─ 4 headless run* ─ 5 regenerate ─ 6 docs
                                             └──── 7 upstream (independent)
  (0 to 6 done; 7 filed as EMF #120)
* step 4.4 is in ModelForge (from Cambium), on Maven Central
```

Phases 1–3 were done and tested entirely in this repository, and phase 3's checks run without the plugin change.

## Risks and open questions

- **JMerge and the existing hand edits.** The `@generated NOT` methods had to be retagged in the same commit that
  switches generation on. Otherwise JMerge keeps the hand versions and the template's output is never seen. Done
  in `02fd51ca`, for six members, after phase 2 had made them identical first.
- **The other side of retagging.** The editor's Vellum members are now `@generated`, so a regeneration through
  *EMF's* templates removes them. That is why the plugin trap above mattered, and why
  `RegeneratingTheSampleChangesNothingTest` holds the bundle to the Vellum templates' output.
- **The editor template's other variants.** `Editor.javajet` has branches for RAP and GWT runtimes. The copies keep
  them untouched, and the includes apply only to the RCP/IDE branch, so nothing changes where Vellum does not run.
- **Live validation.** Only genmodels with `GenDecoration.LIVE` take the anonymous-subclass branch. Phase 3 checks
  that branch's *generated text* on the sample genmodel with live validation switched on. That editor is never
  compiled or opened, so the contract has not yet run on a live-validation editor. Phase 5 is the place for that.
- **Headless dynamic templates** did not work with EMF alone, which was the experiment this list asked for (phase
  4). The plugin compiles them (from Cambium `1a72d21`, so in every ModelForge), and the regen uses that. The precompiled classes remain the
  library route, so every template change is still followed by recompiling them, and a test fails until that is done.
- **The plugin reaches into EMF's adapters.** It reads `getTemplatePath` (private), `getJETEmitterDescriptors` and
  `getInputPathNames` (protected), and fills `jetEmitters` and `gifEmitters` (protected fields), by reflection,
  because EMF offers no hook for a compiled template outside Eclipse. A later `codegen.ecore` that renames one of them
  fails the run with the name, not with a wrong editor.
- **`TemplateCompiler` depends on JETCompiler's directive handling.** It withholds two attributes from the `jet`
  directive. A later `codegen` that validates them somewhere else would bring the workspace error back. That would
  show as a failed compile, not as a wrong editor. If EMF takes the `JETCompiler` fix, the subclass can go, and
  the names in the copies' directives are then validated too.
- **What stays outside on purpose:** the URI seam, recording, one-kind-per-model, presence, labels and closing on
  project removal. Moving them into generated code would make every generated editor depend on the workbench. The
  template only adds what the editor alone can do.
