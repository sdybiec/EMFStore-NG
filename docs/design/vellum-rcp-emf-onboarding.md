# Vellum Workbench — Drill-down: EMF Model Onboarding & Reflective Editing (M2)

- **Status:** **Spec draft, implemented since.** M2 shipped as the `com.vellum.workbench.emf` bundle:
  `ReflectiveModelEditor` (+ its input and action-bar contributor), `WorkbenchEditorRegistry` and
  `ModelEditorOpener` (content-type editor selection with a reflective fallback), `RegisterMetamodelHandler` /
  `WorkbenchMetamodels` / `MetamodelStartup` (the onboarding registry), `ImportModelHandler` / `NewModelHandler` /
  `OpenModelHandler`, and the `VellumLiveResource` family. Its **vocabulary is now reconciled** against the built code — see
  [Reconciled against the code](#reconciled-against-the-code) for the sketch-name → shipped-name map. The prose
  remains the pre-implementation design; where it and the code differ, the code is authoritative.
- **Parent:** [vellum-rcp-application.md](vellum-rcp-application.md) (§6, M2)
- **Grounded in:** `repository-emf` — `EmfModelMapper`, `EmfProject`, `EmfModelElement`, `EmfElementIds`,
  `NotificationChangeRecorder`, `NotificationTranslator`, `CommandStackChangeRecorder`, `StructuredEmfRepository`,
  `ResourcePerModelMapper`, `EmfTypes`/`EmfEnums`/`EmfMaps`/`EmfFeatureMaps`; and `repository-client`
  `ChangeRecorder`, `ProjectSpace`.

Lets a first-time user bring **their own EMF models** — dynamic `.ecore` **and** generated bundles — edit them in
a reflective editor, and have every edit recorded as Vellum operations on the project's pending change package. The
adapter already exists; M2 is the **onboarding registry + editor glue**, not new mapping code.

---

## 1. The pipeline

```mermaid
flowchart LR
  ONB["Onboarding<br/>(.ecore or generated bundle)"] --> REG["Metamodel registry<br/>(EPackages, per workspace)"]
  REG --> RS["EmfModelMapper.newResourceSet(metamodels)<br/>XMI + .ecore factories"]
  RS --> ED["Reflective editor<br/>EditingDomain + CommandStack + Properties"]
  ED --> REC["CommandStackChangeRecorder<br/>→ NotificationChangeRecorder → operations"]
  REC --> PS["ProjectSpace.pending (ChangePackage)"]
  RS --> SER["StructuredEmfRepository<br/>ResourceSet ⇄ versioned Project"]
  PS --> SER
  SER --> SRV["commit / checkout (server)"]
```

## 2. Two onboarding paths → one registry

Both end as an `EPackage` the mapper and the New-Model wizard consult. `EmfModelMapper.newResourceSet` already
registers the XMI **and** `.ecore` resource factories, so a metamodel can be loaded like any model.

```mermaid
flowchart TD
  A{Model form?}
  A -->|".ecore file"| B["load Resource (EcoreResourceFactory)<br/>collect EPackage(s)"]
  A -->|"generated bundle"| C["bundle registers EPackage via<br/>org.eclipse.emf.ecore.generated_package"]
  B --> R["MetamodelRegistry.register(ePackage)<br/>+ EPackage.Registry.INSTANCE[nsURI]"]
  C --> D["discover registered EPackages"] --> R
  R --> W["New Model wizard offers the EPackage's EClasses"]
```

```text
class MetamodelRegistry:                       // per workspace, persisted as a list of nsURIs + .ecore locations
    register(pkg: EPackage):
        EPackage.Registry.INSTANCE[pkg.nsURI] = pkg      // so EmfTypes.resolve + proxy resolution find it
        remember(pkg.nsURI, source)                      // .ecore path (dynamic) or "generated" (bundle)
    all(): EPackage[]                                    // dynamic (loaded) + generated (from generated_package)
    onStartup(): reload dynamic .ecore files; generated packages self-register via the extension point
```

- **Dynamic `.ecore`** — *Import Ecore* loads the file, registers each `EPackage`; instances are dynamic EObjects.
- **Generated bundle** — dropping the model plug-in on the target registers its `EPackage` through EMF's standard
  extension point; the app discovers it. No app change per model.
- **Sample models** ship as `.ecore` + a *New Example Project* wizard so there is something to open immediately.

## 3. Reflective editor stack

Works for **any** `EClass`. Generated models contribute nicer labels/icons via their own item-provider factory;
dynamic models fall back to EMF.Edit's reflective factory — composed so the best available wins.

```mermaid
classDiagram
  class ReflectiveEmfEditor {
    +editingDomain: AdapterFactoryEditingDomain
    +commandStack: CommandStack
    +input: ModelElementId
  }
  class ComposedAdapterFactory {
    +generated item-provider factories (registered)
    +ReflectiveItemProviderAdapterFactory (fallback)
  }
  class PropertiesView { standard EMF.Edit property sheet }
  class EmfProject { XMIResource + metamodel; byId: Map~ModelElementId,EObject~ }
  ReflectiveEmfEditor --> ComposedAdapterFactory
  ReflectiveEmfEditor --> PropertiesView
  ReflectiveEmfEditor --> EmfProject : opens EObject by id
```

- Tree + Properties edit via the `CommandStack` (`SetCommand`/`AddCommand`/…) → undoable, and the unit the
  recorder groups on.
- The editor input is a `ModelElementId`; `EmfProject.element(id)` / `byId` resolves the `EObject`.

### 3.1 Adapter-factory precedence — why generated ItemProviders win over reflective

`ReflectiveModelEditor.newAdapterFactory()` builds the composed factory over EMF's **global item-provider registry**
and adds two factories, in this order:

```java
new ComposedAdapterFactory(ComposedAdapterFactory.Descriptor.Registry.INSTANCE);   // ← registry backing
composed.addAdapterFactory(new ResourceItemProviderAdapterFactory());               // Resource/ResourceSet nodes
composed.addAdapterFactory(new ReflectiveItemProviderAdapterFactory());             // catch-all fallback
```

The registry is populated by generated `.edit` bundles via the `org.eclipse.emf.edit.itemProviderAdapterFactories`
extension, keyed by metamodel nsURI — no compile-time dependency on any specific metamodel. When a metamodel ships
generated Edit code (as the Extended Library sample does), its generated ItemProviders drive the tree, Properties
view, labels/icons and New Child/Sibling menus; a metamodel with no generated code falls through to the reflective
factory. Recording is unaffected — the `NotificationChangeRecorder` turns every edit into a `ProjectSpace` operation
regardless of which item provider produced it.

**Registration order is not a priority list.** The reason the *registry* (generated) factory beats the reflective
factory even though reflective is added to the list is baked into `ComposedAdapterFactory.getFactoryForTypes`. To
adapt an `EObject`, EMF builds `types = [ePackage, IItemLabelProvider.class]` and walks the added factories:

- A factory is returned **immediately** only if it matches all `types` **and** is not a catch-all —
  `!isFactoryForType(ANY_EOBJECT) && !isFactoryForType(ANY_OBJECT)`.
- `ReflectiveItemProviderAdapterFactory` adapts *any* `EObject`, so `isFactoryForType(ANY_EOBJECT)` is `true`: it is
  demoted to a fallback `result`, never returned outright.
- After the loop, if the factory has a registry, it does `getDescriptor(types)` and, on a hit,
  `result = descriptor.createAdapterFactory()` — **overriding** the reflective fallback with the metamodel-specific
  (generated) factory. It also `addAdapterFactory(result)`s it, so the generated factory is instantiated once and
  cached, and its `parentAdapterFactory` is wired to the composed factory (nested adaptations of a domain object's
  children route back through this factory, reflective/resource included, for anything the generated code omits).

So catch-alls are *deliberately deferred* precisely so a type-specific factory — added or from the registry — can
win. Pinned by `GeneratedItemProvidersTest` (an extlibrary `Book` adapts to the generated `BookItemProvider`, not
the reflective one).

> The same registry-backed `ComposedAdapterFactory` is what the generated editor shell uses too (§4.2): opened on a
> `vellum:` URI, an unmodified generated EMF editor edits the checked-out model with its own generated providers.

## 4. Change recording — edits become operations

The client `ChangeRecorder` seam is `install(ProjectSpace)` / `beginComposite()` / `endComposite()`. The EMF
binding implements it: `CommandStackChangeRecorder` groups each executed **command** into one operation;
`NotificationChangeRecorder` translates each EMF `Notification`; both append to the `ProjectSpace` pending change
package.

```mermaid
sequenceDiagram
  actor U as User
  participant ED as Reflective editor (CommandStack)
  participant CR as CommandStackChangeRecorder
  participant NR as NotificationChangeRecorder
  participant T as NotificationTranslator
  participant PS as ProjectSpace.pending
  U->>ED: set attribute / add child (a Command)
  ED->>CR: commandStackChanged (command executed)
  CR->>NR: buffered notifications for this command
  NR->>T: translate(notification)
  T-->>NR: AbstractOperation(s)
  CR->>CR: group buffer → one composite operation
  CR->>PS: append operation
  Note over NR: while applying an INCOMING update, recording is suppressed<br/>(remote changes are not re-recorded as local edits)
```

Wiring (pseudo):

```text
open(project, modelElementId):
    resourceSet = EmfModelMapper.newResourceSet(registry.all())
    domain      = new AdapterFactoryEditingDomain(composedAdapterFactory, new BasicCommandStack(), resourceSet)
    recorder    = new CommandStackChangeRecorder(emfProject.resource(), domain.commandStack())
    recorder.install(projectSpace)          // sink = projectSpace pending
    editorId = selectEditor(model resource content type)     // §4.1 — registered editor, else reflective
    page.openEditor(input(emfProject.element(modelElementId)), editorId)
    // on close: recorder.uninstall()
```

That wiring records over the project's own write-through resource. An editor that instead materializes the
space's project into a resource of its own (`toResource(domainOnly(space.project()), …)`, as the workbench's live
resource, its reflective editor and the SDK's `VellumEmfEditingSession` all do) is editing a **copy**, and each
recorded edit must also reach the space's project or the space keeps its old content under the new version. The
recorders tell the two apart themselves: over a space whose project is an `EmfProject` backed by the very resource
they watch they only record, and over anything else they also apply, and reverse an undo they pop. Nothing is
configured either way. An earlier opt-in for the copy case was missed by one of the three editors, which then
committed correctly and reverted in its author's own view. Hold a new editor to
`EditedModelReachesTheSpaceContract` in `repository-clientkit-testkit`: it checks that the space holds what the
editor shows after its edits, undos and redo.

### 4.1 Editor selection — registered editor by content type, then by file extension, else reflective

The workbench opens a model in the **EMF editor registered for that model's content type** when one exists (a
metamodel's generated editor, contributed via the `org.eclipse.ui.editors` content-type binding); failing that, in
one **declared by file extension** that the bundles link to the namespace (below); and when neither is found it falls
back to the **reflective editor**. This is a pure policy over a registry lookup, so it lives
SWT-free in `core` and is headless-tested:

```text
// com.vellum.workbench.core.editor
EditorRegistry:  editorForContentType(contentTypeId) -> Optional<editorId>   // seam over IEditorRegistry
ModelEditorSelector.select(contentTypeIds  // model's content types, most-specific first):
    for each contentTypeId (most specific → base):
        if registry.editorForContentType(contentTypeId) is present: return registered(editorId)
    return reflectiveFallback()
```

- **Most-specific wins:** Eclipse content types are hierarchical, so a precise editor is preferred over one bound
  to a base type; the reflective editor is used only when nothing purpose-built matches.
- **Fallback set (the tuning point):** "registered" means a *purpose-built* editor. The platform generics
  (default text / system editors) and the reflective editors — Vellum's own and EMF's stock
  `ReflectiveEditorID` — are held in `ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS`; an id in that set counts as
  *not registered*, so it never masks the reflective fallback and the reflective editor is never mistaken for a
  content-type editor. Pass a custom set to the selector to tune it for the workbench's registered editors.
- **Binding (`repository-rcp/com.vellum.workbench.emf`):** the purpose-built-vs-fallback decision lives in the
  (headless-tested) selector; the binding just reports which editor a content type declares. Two subtleties both
  stem from a Vellum model having **no file on disk**:
  - *Detection is by namespace, not file name.* `ModelEditorOpener.namespaceContentTypes` takes the content types
    whose describer declares the model's nsURI (a `namespace` parameter, or a `namespacePattern` that matches it, as
    EMF's generated `RootXMLContentHandlerImpl$Describer` declarations have), then each one's base types, nearest
    first. An unknown or dynamic namespace matches nothing, so its model opens in the reflective editor.
    Until 2026-11-27 this was a probe: a minimal XMI document in the namespace handed to
    `findContentTypesFor(probe, null)`. With no file name the platform returns every content type it cannot rule
    out, which for an undeclared namespace was nearly all of them, the sample's `extendedLibrary` among them; as the
    only one bound to a purpose-built editor it won, so a dynamic metamodel's model was routed to the Extended
    Library editor. The probe looked right only where a matching type existed to sort first. The report below found
    it on its first run. Pinned by `TheEditorChoiceSaysWhyTest`.
  - *Editor resolution reads the `contentTypeBinding` from the extension registry* — **not**
    `IEditorRegistry.getDefaultEditor(name, contentType)`. That API resolves primarily by file name and, for our
    extensionless synthetic name, collapses to the universal `org.eclipse.ui.DefaultTextEditor` (which would open a
    text editor on the model and fail with `can't find IDfind.ext`). `WorkbenchEditorRegistry` instead scans
    `org.eclipse.ui.editors` for an `<editor>` whose `<contentTypeBinding contentTypeId=…>` matches — unambiguous
    for a content-type-only binding. A metamodel with no generated editor yields only the platform text editor's
    binding (a fallback-set id), so the reflective editor is used — never a text editor. Pinned end-to-end by
    `GeneratedEditorOpenTest`, which opens through the real selection path.
- **An editor declared by file extension is found through its bundle.** EMF's editor template writes a
  `contentTypeBinding` only when the genmodel names a content type, and `extensions="…"` on the `<editor>`
  otherwise. A file extension says nothing about a namespace, and until 2026-11-27 such an editor always lost to the
  reflective editor. With the Vellum switch on, generation now refuses a package that names no content type
  (`ContentTypeRequirement`; the guide's §1), so an editor generated with the Vellum templates is always found by
  content type, and this axis remains for editors generated some other way. `ExtensionBoundEditors` is consulted when no content type found an editor, and links one to the
  namespace by where it lives: its **own bundle** registers the namespace's generated package or item providers (all
  tiers in one plug-in), or it **requires the bundle** that registers the namespace's item providers (EMF's default
  model / edit / editor layout). Only item providers count at one remove, since every editor requires
  `org.eclipse.emf.ecore`, which registers Ecore's package. The rules:
  - *Only an editor that can record.* A live model is edited through `VellumCommandStack`, and an editor that builds
    another stack is refused when it opens and replaced by the reflective editor (below). A stock EMF editor is the
    usual find, so taking it would open and close it for nothing. A candidate is taken only when its bundle is wired to
    the bundle that provides `VellumCommandStack`, which the Vellum editor templates require; otherwise it is reported
    and passed over, and the model goes straight to the reflective editor.
  - *One or none.* The nearer link wins. A tie goes to the editor whose extensions include the package's name in lower
    case, EMF's default. A tie still unbroken chooses none, and the report names every candidate.

  Pinned by `ExtensionBoundEditorsTest`, against a fixture in the workbench test bundle: a namespace no content type
  declares and an editor for it declared only by extension.
- **An editor that cannot record is replaced, not fatal.** Whatever chose it, an editor whose editing domain is not
  built on `VellumCommandStack` is refused the live model when it opens (`UnsupportedCommandStackException`), because
  the change package it would record is wrong in ways nothing can detect. Until 2026-11-27 the open failed there, with
  the refusal as an error, so a model whose only registered editor was a stock EMF editor could not be opened at all.
  Now `ModelEditorOpener.openIn` closes the refused editor, takes the live model back from it, and opens the
  reflective editor, with the reason on the status line and, the first time, in the Error Log. The editor is not
  tried again that session, so later opens go straight to the reflective editor. Pinned by
  `ARefusedEditorOpensTheReflectiveEditorTest`, with a test-bundle editor built on a plain `BasicCommandStack`.
- **The choice is reported, never silent.** Each open writes one line to the platform log (the Error Log view):
  the editor chosen, every content type tried with where it came from (the schema's family, a declaration of the
  namespace, or a base type of one) and what it was bound to; when the content types found nothing, every editor
  declared by file extension that was weighed, how it is linked and what became of it; and — when the reflective
  editor still wins for a metamodel with a generated `EPackage` — how an editor is found and when it can be taken. It
  is written once per metamodel and decision in a session, so the second model of a metamodel adds nothing and a changed choice is
  written again. The reflective editor renders the generated item providers (§3.1), so the two editors look alike
  and this line is the way to tell which one opened and why. Worded by `EditorChoiceReport`, from lookups recorded
  as the selector makes them; pinned by `TheEditorChoiceSaysWhyTest`.

### 4.2 Generated editor shell — the `vellum:` URI seam

When §4.1 selects a metamodel's **generated EMF editor**, Vellum opens it on a custom `vellum:` URI scheme and
records every edit to the `ProjectSpace`. Most of the work is done from outside the editor, through that seam, so
there is no editor-binding conflict. What the editor alone can do (build a `VellumCommandStack`, use the
feature-map-safe reflective factory, answer the save methods for a `vellum:` input, offer `VellumUndoAction`) is
**generated**: the Vellum editor templates add it when the genmodel switches them on, and generate EMF's editor
unchanged when it does not ([guide](../vellum-generated-editor-guide.md),
[design note](vellum-aware-generated-editor.md)). The Extended Library sample's editor is generated that way.
This section once said the editor was opened *unmodified*; that stopped being true when the command stack had to
be the editor's own, first as a hand edit and then generated.

- **`VellumModelUri`** encodes `{projectId, modelName, nsUri}` into a `vellum:` URI; `ModelEditorOpener` opens the
  generated editor on a `URIEditorInput` carrying it (the reflective editor keeps its `ReflectiveModelEditorInput`).
- **`VellumLiveResource`** (created by **`VellumLiveResourceFactory`**, registered globally at start-up for the
  `vellum:` protocol) is what the generated editor's own `resourceSet.getResource(uri, true)` resolves. Its `load()`
  materializes the checked-out `ProjectSpace` into itself (`EmfModelMapper`, each element keyed by its stable id)
  and installs the `NotificationChangeRecorder`; `save()` is a no-op — edits are recorded as they are made.
- **Never-dirty:** a generated editor drives its dirty state off its command stack, which would prompt to save on
  close. A template-generated editor answers `isDirty()` itself on a `vellum:` input. For editors that do not,
  `ModelEditorOpener.keepClean` still marks the command stack saved after every change (undo/redo intact), so the
  editor never shows dirty — correct, since edits auto-record and save is a no-op.
- Pinned end-to-end by `GeneratedEditorOpenTest` (SWTBot): the generated editor opens on a `vellum:` model, the
  model materializes into its resource, a `SetCommand` edit becomes a pending `ProjectSpace` operation, and
  `isDirty()` stays `false`.

The generated `.editor` bundle is shipped and content-type-bound; models with no generated editor still open in the
reflective editor (§3), which renders the same generated ItemProviders via the registry (§3.1).

**Where the generated editor's model is built.** The Vellum templates change the editor's command stack, dirty
state, save and undo, not its load: that is EMF's own `createModel`, which calls `getResource(uri, true)` from
`createPages`, on the UI thread. What that costs depends on what `VellumLiveResourceFactory` hands back.
- **With live models on, the default,** `LiveModels.lend` hands the editor the space's own live resource. It was
  built when the space opened, which for Open Model is inside the handler's progress worker, off the UI thread, so
  the UI thread only takes the loan: a URI change and a recorder. Pinned by `AGeneratedEditorBorrowsTheLiveModelTest`.
- **With live models off** (`-Dvellum.structuredSpaces=false`), or when the space holds no loaded resource for the
  namespace, the factory makes a `VellumLiveResource` copy, and its `load` builds the whole model on the UI thread.
  Open Model's off-thread prepare is then unused, because only the reflective editor takes it.

Either editor builds its viewers on the UI thread, as any SWT editor does. Neither mode has been timed on a large
model. Until 2026-11-27 this paragraph said a large model always materializes on the UI thread on this path. That
was true before live models became the default, and is now true only of the copy.

## 5. Workspace ⇄ versioned project

`StructuredEmfRepository` maps a project holding **several** models to a `ResourceSet` of **many** resources — one
**structure** resource (the reserved `ProjectStructure`/`Folder`/`Model` tree) plus **one resource per model**
(`ResourcePerModelMapper`) — and shares/checks-out that set as the single `Project` the server versions.

```mermaid
flowchart LR
  subgraph WS["Workspace ResourceSet"]
    STR["project.structure<br/>(folders / models tree)"]
    M1["model A.xmi"]
    M2["model B.xmi"]
  end
  WS -->|"StructuredEmfRepository.share / checkout"| PRJ["one versioned Project<br/>(server graph)"]
  M1 -.->|"XMI id = ModelElementId (EmfElementIds)"| PRJ
```

- **Identity round-trips:** each `EObject`'s XMI id **is** its `ModelElementId` (`EmfElementIds`), remembered per
  instance so a detach/re-add keeps the same id. Cross-model references serialize because all models share one
  `ResourceSet`.

## 6. New Model / New Example Project

```text
newModel(project, folder, eClass, name):
    root = eClass.EPackage.EFactoryInstance.create(eClass)   // generated factory, or EcoreUtil.create for dynamic
    resource = resourceSet.createResource(uri(name + ".xmi")); resource.contents += root
    structure.addModel(folder, name, resource)               // a MODEL node (DirNode) in the reserved structure
    // the additions are recorded as operations on the pending change package (like any edit)
```

*New Example Project* = register the sample `.ecore`, create a pre-populated instance, and (optionally) share it to
Local Vellum — a one-click trial.

**Load Example: Gutenberg Library** implements this. The bundled sample lives in the client-tier module
`repository-clientkit-samples` (the `library220` + `person` metamodels and the ~4 MB `gutenberg.library` instance),
fronted by a headless `SampleLibrary` provisioner:

```text
SampleLibrary.provisionLocal(workspace, registry, projectId):
    register(registry)                     // materialize library220.ecore + person.ecore together →
                                           //   registry.load(library220) resolves the relative person href,
                                           //   registering BOTH nsURIs (Library 2.2.0 + Person 1.1.0)
    project = toProject(registry)          // newResourceSet(library, person) → loadXmi(gutenberg) → toProject
    return workspace.createLocal(projectId, projectId, project)
```

The `LoadSampleLibraryHandler` runs `provisionLocal` under a progress dialog (the instance maps to thousands of
elements), picks a non-colliding id (`gutenberg-library`, `gutenberg-library-2`, …), and — when a server is
connected — offers to Share it through the same `ShareActions.shareLocal` seam the Share action uses, landing the
evaluator directly in the commit / update / sync / compare / permissions workflow. Client tier only (ADR 0001): the
provisioner never touches the server; Local Vellum is reached over HTTP like any server.

## 7. Applying incoming changes (checkout / update / merge)

Incoming operations reconstruct EObjects **generically**, so no generated code is required to receive a model:

```text
EmfProject.apply(op):
    eClass = EmfTypes.resolve(resourceSet, metamodel, op.type())   // dynamic type resolution
    eo     = EcoreUtil.create(eClass)                              // works for dynamic AND generated EClasses
    … apply attribute/reference change …
// recorder is suppressed during apply; the editor refreshes from EMF notifications (no re-record)
```

Type fidelity is already covered by the adapter: `EmfTypes` (EClass resolution), `EmfEnums` (enum literals),
`EmfMaps`/`EmfFeatureMaps` (maps, feature maps), and multi-valued attributes — the mapping work is done; M2 just
drives it from the UI.

**Reordering a feature-map group member.** Some metamodels expose a many-valued feature as a *derived view*
over a backing `FeatureMap` group — EXTLibrary's `Library.writers`/`employees`/`borrowers` are all derived
containment views over the persistent `people` group (annotation `group=#people`). Dragging to reorder such a
member in the editor does not touch a plain reference; it moves an entry *inside the group*, so EMF fires a
`MOVE` notification on the **group feature** (`people`), not the member. `NotificationTranslator` records that
as a `FeatureMapMoveOperation` (the feature-map analogue of `MReferenceMoveOperation`) — the moved entry, and
the element it contains, are preserved rather than being remove/add'd. Without it a reorder would produce no
operation and Commit would report "nothing to commit."

## 8. Extensibility

| Hook | Use |
|---|---|
| Item-provider factories | a metamodel's generated (or custom) `ItemProviderAdapterFactory` composes in for labels/icons/menus; reflective is the fallback. |
| Custom editors | register an EMF editor for the model's **content type**, or by file extension from a bundle linked to the namespace (§4.1); either way it must build a `VellumCommandStack`. The reflective tree is the fallback when none is found. |
| Metamodel migration | when a checked-out version's metamodel evolved, `cambium` `ModelUpgrader` migrates on load. |
| Large models | `tessera` `TesseraPartitioningStrategy` fragments very large models across resources. |

## 9. Edge cases

| Case | Handling |
|---|---|
| Checkout, metamodel not registered | prompt to *Import Ecore* (or install the bundle); resolve proxies once registered. |
| Same nsURI dynamic vs generated | prefer the generated `EPackage` (it carries behavior); warn on mismatch. |
| Unresolved cross-model proxy | keep as a proxy; resolve when the target model is opened in the same `ResourceSet`. |
| Detach then re-add | id preserved by `EmfElementIds` (remembered per instance) → no spurious create/delete pair. |
| Read-only historical open | open the `checkoutVersion` `Project` with the recorder **not** installed. |

## 10. Testing (M2)

- **Reuse `repository-emf` tests:** `NotificationChangeRecorderTest`, `EmfProjectTest`, the enum/map/feature-map/
  multi-attribute suites already prove the mapping — M2 tests sit on top.
- **Onboarding round-trip:** import `.ecore` → create instance → edit → the pending change package matches the
  expected operations; commit → checkout elsewhere → EObject graph is equal (ids preserved).
- **Generated vs dynamic:** the same edits produce the same operations for a generated model and its dynamic
  `.ecore` twin.
- **Suppression:** applying an incoming update records **no** local operations.
- **UI (SWTBot):** Import Ecore, New Model wizard, reflective edit + Properties, New Example Project.

## 11. Steps feeding M2

1. **`MetamodelRegistry`** (register/persist/reload; dynamic `.ecore` + `generated_package` discovery) + tests.
2. **Composed adapter factory** (generated factories + reflective fallback) and the **reflective editor** +
   Properties.
3. **Recorder glue** — `CommandStackChangeRecorder.install(projectSpace)` on editor open; suppression verified.
4. **New Model / New Example Project** wizards; sample `.ecore`(s).
5. **Structure mapping** — wire the editor/navigator to `StructuredEmfRepository` (structure + per-model resources).
6. **Round-trip + suppression tests** (headless), then SWTBot.

Steps 1, 3, 6 are headless SDK/adapter work (reuse `repository-emf`); 2, 4, 5 are RCP.


## Reconciled against the code

The Status line above records that this note is the **pre-implementation spec** and that the code is
authoritative where the two differ. This section is that reconciliation, done the cheap and durable way: rather
than rewrite a design document into a description of its own outcome, it maps the **sketch vocabulary below to
the built vocabulary**, so a reader who greps a name from this note lands on the type that actually exists.
Everything not listed was checked and matches.

| In this note | Built as |
|---|---|
| `ReflectiveEditorID` | `ModelEditorSelector.VELLUM_REFLECTIVE_EDITOR_ID` and `.EMF_REFLECTIVE_EDITOR_ID` |
| `ProjectStructure` | **still `ProjectStructure`** — it is an EClass in `structure.ecore`, not a Java type. The client-side Java view of the same tree is `client.workspace.directory.{Structure,DirNode}`; `Structure` is a constants holder (`STRUCTURE_ROOT` + the feature names), not a rename of this EClass. |

Verified unchanged: `ModelEditorSelector.DEFAULT_FALLBACK_EDITOR_IDS` (exactly that name),
`ReflectiveModelEditor` + its input and action-bar contributor, `WorkbenchEditorRegistry`, `ModelEditorOpener`,
`RegisterMetamodelHandler`/`WorkbenchMetamodels`/`MetamodelStartup`, and the `VellumLiveResource` family.
