# Outside Eclipse, `dynamicTemplates` makes the generator write empty files and empty existing ones, and report success

*Filed by the user as EMF #122, by its title on EMF. The text below is what was
written to file; the patch and the reproduction it names are the other files in this directory. It is the separate
report promised in the correction comment on #120. The EMF owner asked for a pull request: the branch
[`jetemitter-nothing-to-run`](https://github.com/sdybiec/org.eclipse.emf/tree/jetemitter-nothing-to-run) (`d30fa293`)
on the user's fork, one commit on EMF master `b940729b`, described by `PR.md` here, and opened by the user as
https://github.com/eclipse-emf/org.eclipse.emf/pull/124. After review, the branch carries two more
commits: `ebaa4ce9` drops the guard the throw made dead, and `e1c15311` moves the two messages into `plugin.properties`.*

---

## Summary

A genmodel with `dynamicTemplates="true"`, generated outside a running Eclipse (a Maven or Gradle build, a test, any
`Generator` run on a plain JVM), generates an empty string from every JET template. The generator writes those empty
strings and returns an OK diagnostic:

- **Into an empty directory**, every generated file is empty. Only copied resources such as `.gif` icons are real.
- **In place, over existing code**, JMerge merges the empty source in and removes every `@generated` member. A
  generated editor class is left with its package line, its imports and its comments, and no class declaration.

Nothing is logged and nothing in the diagnostic says anything happened. The attribute is ordinary for a genmodel kept
for the IDE, which is exactly the genmodel a headless build is most likely to be pointed at.

## Versions

- Reproduced with `org.eclipse.emf.codegen.ecore` 2.43.0 and `org.eclipse.emf.codegen` 2.27.0 on Java 21, and again
  with `JETEmitter` compiled from master at `b940729ba08b2499b08ff505d9f038e2e33cdc73` (2026-11-24).
- The patch below is against that commit.

## Reproduce

`ReproduceEmptyOutput.java` (attached) loads a genmodel, points its editor directory at an output directory, sets
`dynamicTemplates`, and runs `Generator` for `EDITOR_PROJECT_TYPE`: once into an empty directory and once over a copy
of an existing editor's `src`. Run on EMF's own Extended Library example:

```
java -cp <codegen.ecore, codegen, ecore, ecore.xmi, common and dependencies> ReproduceEmptyOutput.java \
  examples/org.eclipse.emf.examples.library/model/extlibrary.genmodel \
  examples/org.eclipse.emf.examples.library.editor/src \
  /tmp/repro
```

```
Into an empty directory: severity OK; 10 files written, 8 of them empty
In place: severity OK; EXTLibraryEditor.java 61475 -> 6038 bytes, 78 -> 0 @generated tags
```

The eight empty files are the four Java classes, `plugin.xml`, `plugin.properties`, `build.properties` and
`META-INF/MANIFEST.MF`. The two non-empty files are the icons, which are copied rather than generated.

## Cause

Four steps, each reasonable on its own:

1. `GenModelGeneratorAdapterFactory.initialize` (line 166) copies `genModel.isDynamicTemplates()` into
   `Generator.Options.dynamicTemplates`.
2. `AbstractGeneratorAdapter.setStaticTemplateClass` (line 551) sets the precompiled template class on the emitter only
   when that option is off. With it on, the emitter has no method.
3. `JETEmitter.initialize(Monitor)` (line 397) compiles the template only when `EMFPlugin.IS_ECLIPSE_RUNNING`. Outside
   Eclipse it does nothing, so the emitter still has no method.
4. `JETEmitter.generate(Monitor, Object[], String)` starts from `String result = "";` (line 466) and returns it when
   there is no method to invoke.

`generateJava` and `generateText` then write the empty string like any other result, and in place `JMerger` treats it
as a new version of the file in which every `@generated` member has been deleted.

With `dynamicTemplates` off, step 2 sets the precompiled class and the genmodel's `templateDirectory` is silently
ignored instead. That is a quieter version of the same gap, but it at least generates EMF's own output.

The same empty result can happen inside Eclipse, as far as reading the source goes (this part was not run in an IDE).
When a dynamic template's Java does not compile, `JETEmitter.EclipseHelper.initialize` finds error markers
(`boolean errors = false;` at line 777, `if (!errors)` at 796) and reports them only as progress-monitor subtasks. It
never sets the method, so `generate` returns `""` there too.

## Proposed fix

`JETEmitter.generate` throws a `JETException` when, after `initialize`, there is still no method to run, instead of
returning `""`. That is `jetemitter-nothing-to-run.patch`, ten added lines:

```java
if (method == null)
{
  // Nothing to run: outside a running Eclipse a dynamic template is never compiled, and inside one its Java did
  // not compile. An empty result would be written as an empty file or, merged into an existing one, would empty it.
  //
  throw new JETException
    (EMFPlugin.IS_ECLIPSE_RUNNING ?
       "The template " + templateURI + " did not compile to a class with a method to run" :
       "The template " + templateURI + " has no class to run: dynamic templates are compiled only inside a running Eclipse");
}
```

The existing error handling then does the rest. `generateJava` rethrows, and `AbstractGeneratorAdapter.generate`
turns the exception into an ERROR diagnostic. In `generateText` and `generateProperties` the write comes after
`generate` inside the same `try`, so the exception is logged and the file is not written. That is from the source:
the reproduction never reaches a text template, because each adapter's first template is a Java class.

With the patch, the same reproduction prints:

```
Into an empty directory: severity ERROR (The template editor/Plugin.javajet has no class to run: dynamic templates are compiled only inside a running Eclipse); 0 files written, 0 of them empty
In place: severity ERROR (The template editor/Plugin.javajet has no class to run: dynamic templates are compiled only inside a running Eclipse); EXTLibraryEditor.java 61475 -> 61475 bytes, 78 -> 78 @generated tags
```

The diagnostic's ERROR children are "Generating Java class …EXTLibraryEditorPlugin failed with an unhandled
exception" and the same for `EXTLibraryEditor`, each with the message above. Each adapter stops at its first failing
template, so nothing is written.

### Alternatives considered

- **Fall back to the precompiled class, with a warning,** when `dynamicTemplates` is on outside Eclipse: in
  `setStaticTemplateClass`, or by having `GenModelGeneratorAdapterFactory.initialize` set the option only when Eclipse
  is running. This generates *something*, but not what the genmodel asked for. A genmodel with dynamic templates
  usually has its own `templateDirectory`, and the fallback would generate EMF's default output over code generated
  from those templates, which in place is its own silent loss. If you prefer this, it composes with the patch: the
  throw stays as the backstop for the in-IDE compile-failure case.
- **Only a log line.** Not enough: the run still succeeds and the files are still written empty.

### Compatibility

A caller that relied on `generate` returning `""` for an emitter with no method would now get an exception. That
caller was writing nothing useful already. Inside Eclipse, a dynamic template that compiles behaves exactly as before.
One that does not compile now fails the generation instead of writing an empty file. That change is deliberate, but
it is a behavior change, so it is called out here.

## How it was checked

- The reproduction above, on the 2.43.0 jars and then with master's `JETEmitter` with and without the patch, on
  EMF's Extended Library example and on a regenerated copy of it in our repository. The numbers above are from EMF's
  copy. Ours gave the same file counts, and its editor went from 59,448 bytes to 5,825.
- The patch applies to master with `git apply --check`.
- The patch is independent of the `JETCompiler` report filed alongside this one: each fixes its own reproduction and
  leaves the other's unchanged.

We meet this from a Maven plugin that generates from genmodels. It now refuses a genmodel with `dynamicTemplates`
outside Eclipse unless the build opts out, and it fails any run that writes an empty file. That covers our users. It
does not cover anyone else calling `Generator` headless.
