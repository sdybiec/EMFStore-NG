# JETCompiler: compile templates outside a running Eclipse

Fixes #122.

Any template whose `jet` directive names a package or class failed to compile outside Eclipse, with "Workspace is already closed or not ready yet". All 48 directives among the templates in `org.eclipse.emf.codegen.ecore` name both. Three places in the compile path reach Eclipse-only state, each hiding the next:

1. **`CodeGenUtil.JDTHelper.validatePackageName` / `validateClassName`** call `JavaConventions.validatePackageName` / `validateJavaTypeName`, which ask `ResourcesPlugin.getWorkspace()`. Without the resources bundle they now validate each dot-separated segment with `JavaConventions.validateIdentifier`, which does not use the workspace and which `isValidJavaIdentifier` already uses. `getJavaCompliance` already checks `EMFPlugin.IS_RESOURCES_BUNDLE_AVAILABLE` in the same way.
2. **`JETMark.getLocalFile`** maps a `file:` location to a workspace path through `ResourcesPlugin.getWorkspace()`. It now does so only when the resources bundle is available, and it keeps the location when `getFileForLocation` finds no `IFile`. From the source, that last case is a `NullPointerException` inside Eclipse for a template outside the workspace.
3. **`JETMark.format` and `JETProblemListener.getMessage`** used `CodeGenPlugin.getPlugin()`, which is null outside Eclipse. They now use `CodeGenPlugin.INSTANCE`, which delegates to the plug-in inside it, so the messages are the same there.

**Result.** With the change, valid names compile. An invalid package or class is recorded as a problem, with its location, and repaired, as in the IDE.

**Checked:**
- The reproduction attached to #122 was run on 2.27.0, and on master's classes with and without the change.
- Each of the four changes was removed in turn, and each removal broke a case again.

**Inside Eclipse nothing changes.** Outside it, validation reports errors but not `JavaConventions`' warnings (an upper-case package segment, for example).

**Not part of this change.** With it, `package="1bad.package"` is rejected correctly. The repair in `handleDirective` then keeps the keyword, and `JETSkeleton.setPackageName` throws `IllegalArgumentException: Attempt to insert null sibling`. That repair path looks the same inside Eclipse.
