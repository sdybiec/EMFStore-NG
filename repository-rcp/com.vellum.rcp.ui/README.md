# Vellum RCP integration kit (`com.vellum.rcp.ui`)

The SWT/JFace half of talking to Vellum from an Eclipse RCP application: the thread discipline that keeps a
server round trip off the display thread, and the dialogs that let a user resolve a conflict.

Installed from the **Vellum SDK** feature, beside the headless client tiers. ADR
[0020](../../docs/adr/0020-an-rcp-integration-kit.md) is why it exists as its own bundle rather than as part of
the Vellum Workbench.

## Start here: the one rule

**Never call a Vellum operation from the display thread.** Every gateway method that reaches the server blocks,
and some of them do not look like it — `SyncGateway.conflicts()` reads like an accessor and is a round trip,
because it previews the incoming span before it can build the inbox. A blocked display thread is a frozen
application, and the freeze is invisible in testing until somebody's network is slow.

Wrap the call in one of three shapes, chosen by what the user may do while it runs:

| | use when | the user can |
|---|---|---|
| `BackgroundWork.run(shell, task, work)` | a short round trip | nothing — it is modal |
| `BackgroundWork.reporting(shell, task, work)` | the operation reports progress | watch it |
| `BackgroundWork.abandonable(shell, task, work)` | **stopping is genuinely safe** | stop waiting |

The third is the one to think about. Offer it only where abandoning leaves a state somebody can explain — the
workbench offers it for a pending-attachment upload, because abandoning between two uploads leaves the uploaded
ones deduplicated on the server and the rest pending, and does **not** offer it for a commit, because a user who
stops mid-commit cannot be told whether their work landed.

`ViewRefresh` is the fourth shape and a different problem: a forked read whose answer is dropped if a newer read
has superseded it, so a view that refreshes faster than the server answers cannot paint stale data.

`DisplayUiExecutor` binds the framework-neutral `UiExecutor` seam to an SWT `Display`, which is what lets
auto-update and realtime hop their model mutations onto your UI thread. That seam is
`com.vellum.ui.host.UiExecutor` — its own dependency-free bundle rather than part of the client kit, because
the kit's package name is `com.humanfactor.emf.repository..` and that turned out to be what stopped a consumer
reusing it (ADR 0020 step 6). The old name still resolves, deprecated.

## The conflict dialogs

`MergeActions` + `com.vellum.rcp.ui.dialogs.MergeWizard` present a `MergeSession` from the client kit. Two
entry points, and picking the wrong one is a bug rather than a style choice:

- **`MergeActions.readConflicts(shell, task, gateway, space)`** — when you have no inbox and need one. It forks,
  because `conflicts()` is a round trip.
- **`MergeActions.describe(inbox, space)`** — when a `PushConflictException` already handed you the inbox. No
  fork, because there is no trip to make. **Do not** call `readConflicts` here: the head can move between the
  refusal and the wizard, and the user would be choosing sides on conflicts their push was never refused for.

`CommitDialog` is the message-and-preview form, and it embeds the change tree.

## Settings are yours, not ours

Two assets take a seam instead of reading a preference store, because a widget that reads *our* preferences
cannot live in *your* application:

- `changetree.ChangeTreeSettings` — name display, type icons, auto-expand limit, remembered filter.
- `PlaintextPolicy` — what to do when a connection would send a password without TLS. `PlaintextConnectionGuard`
  takes it as an argument.

Both have a `defaults()` / `from(...)` that works if you supply nothing. See
`com.vellum.workbench.ui.preferences.PreferredChangeTreeSettings` for what binding them to a real preference
store looks like.

## The freeze guard, and the file that is a template

The Vellum Workbench's own protection against this whole class of bug is a derived guard:
`DisplayThreadTransportCallsTest` walks the compiled call graph from one primitive
(`java.net.http.HttpClient.send`) and lists every UI entry point from which a blocking call is reachable on the
display thread. It asserts that list against `display-thread-transport-calls.txt` **in both directions** — a new
line is a freeze nobody meant to add, a line that goes is a fix.

**You can run that guard against your own application, and you should not copy it.** The reusable half is
published separately, as a **test-scoped** Maven artifact — deliberately not a plugin in the SDK feature, so a
bytecode reader never lands in your install:

```xml
<dependency>
  <groupId>com.humanfactor.emf</groupId>
  <artifactId>repository-buildscan</artifactId>
  <version><!-- the version of the kit you depend on --></version>
  <scope>test</scope>
</dependency>
```

It has **no dependencies of its own** — not even a test framework — because it goes on your test classpath and
we do not get to choose what is on it. So nothing in it asserts: `DisplayThreadRule` returns the inventory and
a two-way verdict, and the assertion, its message and its tolerances are yours.

```java
var rule = DisplayThreadRule.over(new DisplayThreadRule.Config(
        myCompiledOutputDirs,
        List.of("com/example/"),                       // whose callees the graph follows
        List.of("com/example/ui/"),                    // which of them is display-side code
        DisplayThreadRule.publicStaticsOf(myCompiledOutputDirs,
                List.of("com/vellum/rcp/ui/BackgroundWork", "com/vellum/rcp/ui/ViewRefresh")),
        detachedDeclarations,                          // see detached-callbacks.txt, below
        "com/humanfactor/emf/repository/api/RepositoryEndpoint", "commit",   // YOUR blocking call
        true));

var verdict = rule.verdict(Files.readAllLines(myAcknowledgedFile));
// assert verdict.agrees(), with rule.chains(verdict.appeared()) in the message
```

Two things about that configuration are worth knowing, because both look like problems and are not.

**Your blocking primitive does not have to be inside a jar you can scan.** Ours is
`java/net/http/HttpClient#send` — a JDK class, never among the scanned roots. The graph terminates on a
*reference* in your bytecode, so naming a Vellum API method works identically and no jar reading is involved.
Pick the operation whose cost you care about; if your own code opens sockets too, run the rule twice.

**Your acknowledged file starts empty.**

> **`display-thread-transport-calls.txt` is a template, not content.** The copy in this repository names *our*
> four acknowledged entries. Yours starts **empty** and fills with yours. An adopter who keeps our lines will
> see the guard fail on entries that do not exist in their application and conclude the guard is broken.

The same applies to `detached-callbacks.txt`, which declares the points where a callback legitimately leaves the
display thread — each line is a claim about a framework method's contract, so it is worth a file with a reason
per line rather than a literal in a test. And one thing to get right: the scope is a **list of package
prefixes**. Ours is `com/vellum/workbench/` plus `com/vellum/rcp/`. Code outside those prefixes is not watched —
which we learned by moving `BackgroundWork` out of the first one and silently losing coverage of it for a
commit.

What is *not* shipped is this project's nine assertions, two of which name our own classes. They stayed in
`repository-integration-tests`, and they drive the published surface rather than a private copy of it — so if a
release broke something an adopter needs, our own build stops compiling.

## A starter host

`com.vellum.workbench.minimal` is five classes — an application, two advisors, an action-bar advisor and a
perspective factory — and is the smallest thing in this repository that boots a Vellum-aware RCP shell. Read it
before writing your own `WorkbenchAdvisor`; it is also the host that `com.vellum.workbench.minimal.tests`
drives, so it is known to work rather than merely illustrative.

## What this bundle deliberately does not require

No `org.eclipse.ui`, no workbench bundle, no metamodel binding. Four platform bundles
(`org.eclipse.core.runtime`, `org.eclipse.core.jobs`, `org.eclipse.swt`, `org.eclipse.jface`) and a handful of
client-kit packages.

That is a property worth protecting rather than an accident: an RCP host has `org.eclipse.ui` anyway, but a kit
that requires it cannot be used from a plain SWT/JFace application. The change tree's label provider used to
pull it in only to load eight icons from a hard-coded bundle id, which is exactly the kind of dependency that
accumulates unnoticed.

**OSGi bindings with no UI live next door**, in `com.vellum.rcp.platform`: a `CredentialStore` over Equinox
secure storage and a `TrustStoreManager` rooted in the bundle state location. They are separate so a headless
OSGi consumer need not pull SWT in to get a credential store.
