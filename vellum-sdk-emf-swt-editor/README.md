# vellum-sdk-emf-swt-editor

A standalone (non-RCP) SWT model editor that integrates Vellum's Workspace SDK
(`repository-clientkit` / `repository-clientkit-emf`) with EMF.Edit `ItemProvider`s — the plain-SWT counterpart of the
RCP `com.vellum.workbench.*` bundles, and the kit's second reference consumer alongside `repository-clientkit-cli`.

The design note *"Vellum in Plain SWT"* (`docs/design/vellum-plain-swt.html`) explains the architecture.

## What builds, and what's opt-in

**Default build (`mvn test`) — the headless integration core, SWT-free, in the reactor, smoke-tested:**

| File | Role |
|------|------|
| `VellumEmfEditingSession` | The spine and the actual deep integration: an EMF `AdapterFactoryEditingDomain` + `BasicCommandStack` with a `CommandStackChangeRecorder` installed on a `ProjectSpace`. After construction, every command-stack edit is recorded to the project's pending change package. Also `undo`/`redo`/`revertToBase`/`applyIncoming` and `EditActivity`. |
| `VellumEditorSession` | The app shell that replaces `WorkbenchSession` + the RCP `*Service` layer: owns the `WorkspaceView`, holds open editing sessions, and supplies a `WorldSource` body (`serverProjects()`) + an `AutoUpdateReactions` for the live managers. |
| `TimeTravel` | The version-reconstruction helper the SDK lacks (feature 9): reconstruct a model *as of* a past version from `HistoryGateway.changesBetween` + `AbstractOperation.reverse`. |

`VellumEmfEditingSessionSmokeTest` proves, with no display, that a command-stack edit is recorded to the `ProjectSpace`
pending log, that undo canonizes it away, and that `TimeTravel` round-trips.

**Opt-in `swt` profile (`mvn -Pswt compile`) — the SWT UI binding (`src/swt/java`):**

- `SwtUiExecutor` — the SDK `host.UiExecutor` over an SWT `Display`, the one threading funnel.
- `VellumModelEditorView` — the JFace `TreeViewer` over a `VellumEmfEditingSession`: `AdapterFactoryContentProvider` /
  `AdapterFactoryLabelProvider` render the ItemProviders (labels, icons, tree structure); a New Child context menu
  drives edits through the session's command stack (so they land in the pending log and are undoable); and selection is
  reported as a `ModelElementId` for per-element presence. Stock EMF.Edit — the same wiring the RCP
  `ReflectiveModelEditor` does in a workbench part, in a plain `Composite`.

The `swt` profile adds the `src/swt/java` source root and the JFace + SWT-fragment + `emf.edit` dependencies. It
**compiles from Maven** — verified on Linux/GTK with `mvn -Pswt compile` (JFace `3.35.0`, `org.eclipse.swt.gtk.linux.x86_64`
`3.128.0`, `emf.edit` `2.16.0`). Two Maven-packaging facts shape it, both handled in the pom:

- `emf.edit.ui` is **p2-only** (not on Maven Central), so the view wraps `emf.edit`'s `AdapterFactoryItemDelegator`
  directly instead of using `AdapterFactoryContentProvider`/`LabelProvider`. Tradeoff: text labels, no ItemProvider
  **icons** (their EMF→SWT image conversion is what `emf.edit.ui` adds) — swap the two inner providers for
  `emf.edit.ui`'s when building against a p2 target platform.
- JFace pulls the `org.eclipse.platform:org.eclipse.swt` **aggregator**, whose POM is broken for Maven (an unresolved
  `${osgi.platform}` placeholder); the pom **excludes** it and supplies the platform fragment directly.

Pick the SWT fragment for your OS/arch (`gtk.linux.x86_64` / `cocoa.macosx.{x86_64,aarch64}` / `win32.win32.x86_64`),
usually via one OS-activated profile each. Running the view (not just compiling it) needs a display. The default build
needs none of this and stays green everywhere.

The full live-manager wiring (`PresenceManager`, `AutoUpdateManager` — whose constructors also want the
conflict-resolution seams) and the JFace `TreeViewer` over the ItemProviders are shown in the design note; the pieces
they need (`serverProjects()`, `reactions()`, `ui()`, `admission()`, `adapterFactory()`, `editingDomain()`) are all
exposed here.
