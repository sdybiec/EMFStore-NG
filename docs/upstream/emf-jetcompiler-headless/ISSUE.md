# `JETCompiler` fails outside Eclipse on any template whose `jet` directive names a package or class

*Filed by the user as EMF #121, by its title on EMF. The text below is what was
written to file; the patch and the reproduction it names are the other files in this directory. It expands the second
"related" item of #120. The EMF owner asked for a pull request: the branch
[`jetcompiler-headless`](https://github.com/sdybiec/org.eclipse.emf/tree/jetcompiler-headless) on the user's fork,
opened by the user as https://github.com/eclipse-emf/org.eclipse.emf/pull/125.*

*After review it was **narrowed** to the two `CodeGenPlugin.INSTANCE` changes (`JETMark.format`,
`JETProblemListener.getMessage`), one commit, `f23605e9`, with no `Fixes` line. Standalone compilation was never a design
point for EMF, so the name validation and `getLocalFile` changes below are not proposed any more; this text and
`jetcompiler-headless.patch` record the original proposal. `PR.md` is the narrowed description.*

---

## Summary

`JETCompiler` can be used without a running Eclipse: it reads templates by URI, and `JETSkeleton` needs only classes
from JDT core and `core.resources` on the classpath. But any template whose `jet` directive has a `package` or `class`
attribute (all 48 `jet` directives among the templates in `org.eclipse.emf.codegen.ecore` 2.43.0 have both) fails to compile headless with:

```
java.lang.IllegalStateException: Workspace is already closed or not ready yet. Consider tracking the
org.eclipse.core.resources.IWorkspace service (…) instead of calling the static method here to prevent such issues!
```

That holds whether the names are valid or not. When the names are invalid and the workspace is not reached first, the
error report itself fails, with a `NullPointerException` from `CodeGenPlugin.getPlugin()`.

The use case is precompiling templates in a build: a project that ships its own or modified templates and wants them
compiled to Java classes by Maven or Gradle, as EMF's own precompiled templates are. Today that needs a `JETCompiler`
subclass that withholds `package` and `class` from `handleDirective` and sets them on the skeleton afterwards. That
also skips their validation.

## Versions

- Reproduced with `org.eclipse.emf.codegen` 2.27.0 (`org.eclipse.jdt.core` 3.47.0, `org.eclipse.core.resources`
  3.24.100) on Java 21, and again with the classes below compiled from master at
  `b940729ba08b2499b08ff505d9f038e2e33cdc73` (2026-11-24).
- The patch is against that commit.

## Reproduce

`ReproduceHeadlessJETCompiler.java` (attached) writes three one-line templates and compiles each with
`new JETCompiler(templateURI)`: valid names, an invalid package, and an invalid class.

```
java -cp <codegen, common, jdt.core, core.resources and dependencies> ReproduceHeadlessJETCompiler.java /tmp/repro
```

```
package="com.example.templates" class="T": java.lang.IllegalStateException: Workspace is already closed or not ready yet. …
package="1bad.pkg" class="T": java.lang.IllegalStateException: Workspace is already closed or not ready yet. …
package="com.example.templates" class="1T": java.lang.IllegalStateException: Workspace is already closed or not ready yet. …
```

## Cause

There are three places where the compile path reaches Eclipse-only state. Each one hides the next.

1. **Validating the names.** `JETCompiler.handleDirective` validates `package` and `class` (lines 640 and 683) through
   `CodeGenUtil.validatePackageName` / `validateClassName`. These go to `JDTHelper` whenever JDT's classes load, and
   `JDTHelper` calls `JavaConventions.validatePackageName` (line 1630) and `validateJavaTypeName` (line 1623). Both call
   `ResourcesPlugin.getWorkspace()` (in `JavaConventions` 3.47.0 at lines 648 and 538), which throws outside Eclipse.
   `JDTHelper.getJavaCompliance` already knows this: it asks the workspace only when
   `EMFPlugin.IS_RESOURCES_BUNDLE_AVAILABLE`, which is false unless Eclipse is running with `core.resources` resolved.
   The two validators do not check that flag.
2. **Locating the problem.** For an invalid name, `handleDirective` reports a problem whose message is built by
   `JETMark.format`, which calls `JETMark.getLocalFile`. For a `file:` template URI that maps the location to a workspace
   path through `ResourcesPlugin.getWorkspace()` (line 218), and throws in the same way. Inside Eclipse, for a file
   outside the workspace, `getFileForLocation` returns null and the next line throws a `NullPointerException` (from the
   source; not run in an IDE).
3. **Wording the problem.** `JETMark.format` (line 264) and `JETProblemListener.getMessage` (line 98) look the message
   up through `CodeGenPlugin.getPlugin()`, which is null outside Eclipse. `CodeGenPlugin.INSTANCE` is the resource
   locator that works in both.

The invalid class `1T` shows the layering on master. `validateJavaTypeName` rejects it before reaching the workspace,
and the run then fails at step 3 instead:

```
java.lang.NullPointerException: Cannot invoke "org.eclipse.emf.codegen.CodeGenPlugin$Implementation.getString(String, Object[])"
because the return value of "org.eclipse.emf.codegen.CodeGenPlugin.getPlugin()" is null
```

(That is with a template path and a relative template name, so step 2's `file:` branch is not taken. With the
reproduction's absolute URI, step 2 throws first.)

## Proposed fix

`jetcompiler-headless.patch`, four changes in three files of `org.eclipse.emf.codegen`:

- **`CodeGenUtil.JDTHelper.validatePackageName` / `validateClassName`**: when `!EMFPlugin.IS_RESOURCES_BUNDLE_AVAILABLE`,
  validate each dot-separated segment with `JavaConventions.validateIdentifier`, which does not use the workspace and
  which `JDTHelper.isValidJavaIdentifier` (line 1526) already uses. The first ERROR is returned as the diagnostic.
  Inside Eclipse nothing changes.
- **`JETMark.getLocalFile`**: map a `file:` location to a workspace path only when
  `EMFPlugin.IS_RESOURCES_BUNDLE_AVAILABLE`. When the location is not in the workspace (`getFileForLocation` returns
  null), keep it as it is.
- **`JETMark.format`** and **`JETProblemListener.getMessage`**: `CodeGenPlugin.INSTANCE.getString` instead of
  `CodeGenPlugin.getPlugin().getString`. Inside Eclipse `INSTANCE` delegates to the plug-in, so the messages are the
  same.

With the patch, the reproduction prints what the IDE does. The names are validated, an invalid one is recorded as a
problem with its location, and it is repaired the way `handleDirective` already repairs it:

```
package="com.example.templates" class="T": package com.example.templates; public class T
package="1bad.pkg" class="T": package _1bad.pkg; public class T | recorded: The value '1bad.pkg' for the attribute named 'package' is invalid; '1bad' is not a valid Java identifier in 'file:///tmp/repro/jet…/T.javajet' at line 1 column 18
package="com.example.templates" class="1T": package com.example.templates; public class _1T | recorded: The value '1T' for the attribute named 'class' is invalid; '1T' is not a valid Java identifier in 'file:///tmp/repro/jet…/T.javajet' at line 1 column 48
```

### What the headless validation does not do

`JavaConventions.validatePackageName` also gives WARNINGs, for example for an upper-case segment. The per-segment
check returns only ERRORs, so headless those warnings are not reported. An invalid name is still caught, and nothing
that compiles today stops compiling.

### Not part of this patch

With the patch, `package="1bad.package"` is rejected correctly, since `package` is a keyword. The repair that follows
in `handleDirective` then fails. `CodeGenUtil.validJavaIdentifier` fixes characters, not keywords, so the repaired
name `_1bad.package` is still invalid. `JETSkeleton.setPackageName` gets null from `createPackage` and throws
`IllegalArgumentException: Attempt to insert null sibling`. That repair path is the same inside Eclipse, so this is
probably not headless-specific; it was not run in an IDE.

## How it was checked

- The reproduction on the 2.27.0 jar, then with master's four classes compiled with and without the patch.
- Leave-one-out: each of the four changes was reverted in turn and the reproduction rerun. Without the `CodeGenUtil`
  change, all three templates still fail on the workspace. Without either message change, both invalid names fail with
  the `getPlugin()` NullPointerException. Without the `getLocalFile` change, both invalid names fail on the workspace
  when the template is named by absolute `file:` URI, as in the reproduction. (With a template path and a relative
  name they pass.)
- The patch applies to master with `git apply --check`.
- It is independent of the `JETEmitter` report filed alongside this one: each fixes its own reproduction and leaves
  the other's unchanged.
