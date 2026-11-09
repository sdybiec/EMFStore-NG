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

- `SwtUiExecutor` — `com.vellum.ui.host.UiExecutor` over an SWT `Display`, the one threading funnel. (That seam
  was `clientkit.host`'s until ADR 0020 step 6 gave it a bundle whose package name is not the persistence
  SDK's; the old name still resolves, deprecated.)
- `VellumModelEditorView` — the JFace `TreeViewer` + property table over a `VellumEmfEditingSession`, built on
  `org.eclipse.emf.edit.ui`: `AdapterFactoryContentProvider`/`AdapterFactoryLabelProvider` render the tree with
  ItemProvider **icons**; `UndoAction`/`RedoAction` bind the command stack; and a context menu runs
  **Cut/Copy/Paste/New Child/Delete** as EMF commands. Every edit flows through the session's command stack, so it lands
  in the `ProjectSpace` pending log and is undoable; selection is reported as a `ModelElementId` for per-element presence.

  > **Note — `ExtendedPropertySheetPage` is workbench-coupled.** EMF.Edit's `ExtendedPropertySheetPage` is a workbench
  > Properties-view page; its constructor calls `PlatformUI.getWorkbench()` (for the clipboard's display), so it cannot
  > be instantiated in a non-RCP app — the xvfb smoke test confirmed this with `IllegalStateException: Workbench has not
  > been created yet`. The view therefore uses a **standalone property table**: a JFace `TableViewer` over the same
  > `IItemPropertySource`/`IItemPropertyDescriptor` the property sheet renders, with an editable value column
  > (`TextCellEditor`) that writes back through a `SetCommand` on the command stack (so a property edit is recorded and
  > undoable too). Single-valued `EAttribute`s are editable; type-specific cell editors (combo for enums/booleans) are a
  > natural extension.

**Tests.** `VellumEmfEditingSessionSmokeTest` (headless, default) covers the integration core. `VellumModelEditorViewSwtSmokeTest`
(`src/swt-test/java`, `-Pswt` only) is a **live SWT** test: it builds the tree + property table on a real `Shell`,
selects an element, and edits through the command stack. Run it under a display — `xvfb-run mvn -Pswt test`; without one
it `Assume`s out (skips) so `-Pswt test` stays green on a headless box. Two separate reasons make it skip, and the
abort message says which: no display (an `SWTError`), or no loadable SWT native library for this platform (a
`LinkageError` out of `Display`'s static initializer). The second used to be uncaught, so on a container without the
GTK natives the class **errored** instead of skipping and this paragraph was not true; it is now.

### One-time setup: mirror the p2-only EMF UI bundles

`org.eclipse.emf.edit.ui` and its sibling `org.eclipse.emf.common.ui` are **p2-only** — not on Maven Central. Before the
first `-Pswt` build, mirror them into your local repo (version-matched to the reactor's `emf.edit` 2.16.0 — EMF 2.20):

```sh
./mirror/install-emf-ui.sh      # downloads the two p2 jars, installs them with curated POMs
mvn -Pswt compile               # JFace + SWT fragment + Platform UI bundles resolve from Central
```

This is the same p2→Maven mechanism as the `emf-p2-mirror` tool in the EMF-Model-Evolution project (download each
`plugins/<id>_<osgiVersion>.jar`, install with a curated POM), reduced to the two artifacts this module needs — that
mirror is pinned to a newer EMF (2.46) whose `edit.ui` 2.27 would not pair with `emf.edit` 2.16.0. The curated POMs live
in `mirror/`. Everything else — JFace, the OS-specific SWT fragment (`gtk.linux.x86_64` / `cocoa.macosx.*` / `win32.*`,
one per OS-activated profile), and the Platform UI bundles (`ui.workbench`, `ui.views`, `core.runtime`) — resolves from
Central; the pom excludes the broken `org.eclipse.swt` aggregator and supplies the fragment directly. Running the view
(not just compiling) needs a display.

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
