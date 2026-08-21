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

**Opt-in `swt` profile (`mvn -Pswt compile`) — the SWT UI binding:**

- `SwtUiExecutor` (`src/swt/java`) — the SDK `host.UiExecutor` over an SWT `Display`, the one threading funnel.

The `swt` profile adds the `src/swt/java` source root and the SWT/JFace/`emf.edit.ui` dependencies. It is opt-in
because plain Maven Central is **not** a reliable SWT source (the `org.eclipse.platform:org.eclipse.swt` aggregator POM
is broken for Maven consumers, and `emf.edit.ui` is not published for every EMF release). Feed SWT/JFace/`emf.edit.ui`
from the same p2/target-platform tooling the RCP side uses, or a Maven mirror that republishes the SWT fragments; the
coordinates in `pom.xml` are illustrative. The default build needs none of this and stays green everywhere.

The full live-manager wiring (`PresenceManager`, `AutoUpdateManager` — whose constructors also want the
conflict-resolution seams) and the JFace `TreeViewer` over the ItemProviders are shown in the design note; the pieces
they need (`serverProjects()`, `reactions()`, `ui()`, `admission()`, `adapterFactory()`, `editingDomain()`) are all
exposed here.
