# Design note — A Vellum-aware generated EMF editor, and the JET templates that generate one

**Status:** not built — a plan; only its phase 0, in the workbench, is done (`24ede537`). Written on 2026-11-21
against EMF codegen **2.43**, the version `repository-rcp/emf-codegen` pins. Every template fact below was checked
in that jar, not recalled.

## Where it stands

The Vellum Workbench opens a metamodel's generated EMF editor on a `vellum:` URI (`vellum-rcp-emf-onboarding.md`
§4.2) and does most of the work from outside it:
- the global `vellum:` resource factory loads the live model;
- `ModelEditorOpener` binds the editor's command stack to the recorder, and refuses an editor whose stack cannot
  record correctly;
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

### Phase 1 — write the contract down as a test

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

### Phase 2 — make the sample editor what the template will generate

Hand-edit `EXTLibraryEditor` to the exact shape the template will emit, so phase 4 has a target to diff against:
- `isDirty()` answers false for a `vellum:` input;
- `doSave` does nothing for a `vellum:` input;
- `isSaveAsAllowed()` answers false for a `vellum:` input.

These need the scheme without the workbench. `VellumModelUri` lives in `com.vellum.workbench.emf`, so a
`VellumUris.isVellum(URI)` goes into `repository-clientkit-emf`, which the editor already requires, and
`VellumModelUri` uses it.

*Check:* the phase 1 contract passes in full. `keepClean` stays for third-party editors that are not yet
template-generated, and the contract test runs with it disabled, to show the editor no longer needs it.

### Phase 3 — the templates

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

### Phase 4 — run the templates, in the IDE and headless

**In the Eclipse IDE**, nothing more is needed. Set `dynamicTemplates="true"` and
`templateDirectory="/<project>/templates"` on the genmodel; EMF compiles the templates as it generates.

**Headless, as this repository regenerates**, it is not that simple:
- EMF's dynamic templates are compiled at generation time through `JETEmitter`, which normally needs an Eclipse
  workspace. Not tried here.
- `emf-codegen-maven-plugin` (in the EMF-Model-Evolution project) has **no template parameter**. It registers EMF's
  own generator adapter factories itself.

The dependable route uses only what 2.43 exposes, all checked:
1. Compile the templates to Java at build time with `org.eclipse.emf.codegen.jet.JETCompiler` (in `codegen` 2.27),
   with EMF's base templates on the include path so `Header.javajetinc` resolves.
2. Subclass the generator adapters and override `getJETEmitterDescriptors()`. In `GenPackageGeneratorAdapter`,
   replace `EDITOR_ID` (9) and `ACTION_BAR_CONTRIBUTOR_ID` (11); in `GenModelGeneratorAdapter`, replace
   `EDITOR_MANIFEST_MF_ID` (11). Each points at the precompiled classes, which load through the adapter's class
   loader.
3. Register a generator-adapter factory for those adapters.
4. **A change in `emf-codegen-maven-plugin`:** a parameter naming extra generator-adapter factories to register,
   taken from the plugin's dependencies. That project is outside this repository and this session's access, so this
   step is yours to make or to add the repository for.

*Check:* the headless run with the switch **on** regenerates `EXTLibraryEditor`, and it equals phase 2's
hand-edited editor except for comments.

### Phase 5 — regenerate the sample from the templates

- Turn the switch on in `extlibrary.genmodel`.
- Regenerate.
- Change the five `@generated NOT` tags to `@generated`, so the template owns them from now on.

*Check:* the diff against phase 2 is empty apart from comments and tags. The full workbench suite and the phase 1
contract pass on generated code. Remove each include in turn and watch the contract fail on its item.

### Phase 6 — documents a metamodel owner can follow

- **`vellum-rcp-emf-onboarding.md` §4.2:** the generated editor is template-generated, not hand-edited.
- **A short guide**, "make your generated editor Vellum-aware":
  - the annotation;
  - the template directory, for the IDE;
  - the generator-adapter factory, for headless builds;
  - the two required bundles;
  - the contract test to run.
- **`UnsupportedCommandStackException`'s message:** point at the guide instead of describing the hand edit.

### Phase 7 — offer EMF the hooks

Propose the hook lines from phase 3 to EMF, the same way as the `EcoreEList.contains` report in
`docs/upstream/emf-ecoreelist-contains/`:
- a command-stack override include in `Editor.javajet`;
- save-semantics includes;
- an insert point in `ActionBarContributor.javajet`.

If accepted, the copies of `Editor.javajet` and `ActionBarContributor.javajet` disappear, and only include files
remain.

## Order, and what each step depends on

```
0 (done) ─ 1 contract ─ 2 sample by hand ─ 3 templates ─ 4 headless run* ─ 5 regenerate ─ 6 docs
                                                    └──── 7 upstream (independent)
* step 4.4 needs a change in emf-codegen-maven-plugin, outside this repository
```

Phases 1–3 can be done and tested entirely in this repository. Phase 3's switch-off check can run in the IDE, or
through `JETCompiler` alone, before the plugin change exists.

## Risks and open questions

- **JMerge and the existing hand edits.** The five `@generated NOT` methods must be retagged in the same commit
  that switches generation on. Otherwise JMerge keeps the hand versions and the template's output is never seen. In
  this repository that is safe, because phase 2 makes them identical first.
- **The editor template's other variants.** `Editor.javajet` has branches for RAP and GWT runtimes. The copies keep
  them untouched, and the includes apply only to the RCP/IDE branch, so nothing changes where Vellum does not run.
- **Live validation.** Only genmodels with `GenDecoration.LIVE` take the anonymous-subclass branch. The phase 3
  include handles both; the contract test should run on one genmodel of each kind.
- **Headless dynamic templates** may work after all. If `JETEmitter` runs in the plugin's isolated class loader
  without a workspace, phase 4 reduces to a `templateDirectory` URI mapping, and that is worth one experiment before
  writing adapters.
- **What stays outside on purpose:** the URI seam, recording, one-kind-per-model, presence, labels and closing on
  project removal. Moving them into generated code would make every generated editor depend on the workbench. The
  template only adds what the editor alone can do.
