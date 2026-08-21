# vellum-sdk-emf-swt-editor — design sketch (not yet built)

A **skeleton** for a standalone SWT model editor that integrates deeply with Vellum's Workspace SDK
(`repository-clientkit` / `repository-clientkit-emf`) while leveraging EMF.Edit `ItemProvider`s — **without any RCP /
Eclipse-workbench coupling**. It is the plain-SWT counterpart of the RCP `com.vellum.workbench.*` bundles, and the
second reference consumer of the kit alongside `repository-clientkit-cli`.

**Status: illustrative sketch.** These sources name the real SDK seams (verified against the kit) but have **not been
compiled**, and the module is deliberately **not** listed in the root reactor `pom.xml`, so it does not affect the
build. Two things must be resolved to turn it into a building module:

1. **SWT / JFace dependencies.** SWT ships as platform-specific artifacts. The RCP side gets them via Tycho/p2; a
   plain-Maven module uses the Maven-published coordinates, e.g. `org.eclipse.platform:org.eclipse.jface` plus an SWT
   fragment such as `org.eclipse.platform:org.eclipse.swt.gtk.linux.x86_64` (choose per OS, or via profiles). See the
   commented block in `pom.xml`.
2. **Record/method arity.** A couple of SDK record constructors (`PresenceManager.World`, `AutoUpdateManager.World`)
   carry more fields than the sketch fills; complete them against the actual records when wiring for real.

See the rendered design note *"Vellum in Plain SWT"* for the architecture this scaffolds.

## Files

| File | Role |
|------|------|
| `SwtUiExecutor` | SDK `host.UiExecutor` bound to an SWT `Display` (the standalone `DisplayUiExecutor`). |
| `VellumEditorSession` | The app shell that replaces `WorkbenchSession` + every RCP `*Service`: owns the workspace, session, connectivity, sync engine, presence, and auto-update managers. |
| `VellumModelEditor` | The editor spine — `EmfModelMapper` `ResourceSet` + `ComposedAdapterFactory` (ItemProviders) + `AdapterFactoryEditingDomain`/`BasicCommandStack` + `TreeViewer`, with a `CommandStackChangeRecorder` installed on the `ProjectSpace`. |
| `TimeTravel` | The one genuine gap (feature 9): reconstruct a model *as of* a past version from `HistoryGateway.changesBetween` + `AbstractOperation.reverse`. |
