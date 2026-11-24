# Editor templates: hooks for the command stack, the save methods, and extra members

*Filed as https://github.com/eclipse-emf/org.eclipse.emf/issues/120 on 2026-11-24, from an earlier version of this
text. The related section below has been corrected since; the filed one says a headless genmodel's dynamic
templates fall back to EMF's precompiled classes, which holds only with `dynamicTemplates` off. The correction is
for posting as a comment on #120. The patch and the example include files are the other files in this directory.
The two "related" items below are drafted as their own reports, with reproductions and patches, in
`docs/upstream/emf-headless-dynamic-templates/` and `docs/upstream/emf-jetcompiler-headless/`.*

*The EMF owner asked for a pull request. It is the branch
[`editor-template-hooks`](https://github.com/sdybiec/org.eclipse.emf/tree/editor-template-hooks) (`8c9ab677`) on the user's fork, one commit on EMF master
`b940729b` that carries the patch and the regenerated `Editor.java` and `ActionBarContributor.java`. Its description
is `PR.md` here. Opened by the user as https://github.com/eclipse-emf/org.eclipse.emf/pull/123.*

---

## Summary

`Editor.javajet` has one extension point, `Editor/addItemProviderFactories.{override,insert}.javajetinc`, and
`ActionBarContributor.javajet` has none. A tool that needs a generated editor to differ in a few well-defined places
has two choices today. It can ask every metamodel owner to hand-edit the generated code, or it can ship a full copy of
both templates and keep re-syncing it with EMF.

This proposes eight include points, in the style of the existing one. Each is invisible when its include file is
absent: the patched templates generate exactly what they generate today, byte for byte. Together they let a template
directory hold **only include files**.

## The use case

We have a repository for EMF models that records edits as they are made. It opens a metamodel's generated editor on
its own URI scheme, and most of the integration happens from outside the editor: a resource factory, a recorder bound
to the editor's command stack, selection listeners. Four things cannot be done from outside, because the generated
editor builds or answers them itself.

| Where | Change | Why it has to be in the editor |
|---|---|---|
| `initializeEditingDomain` | a `BasicCommandStack` subclass | The stack is constructed there and the editor exposes no setter. Ours says where a user action begins and ends, which a plain stack cannot. |
| `initializeEditingDomain` | a different reflective item-provider factory | It is added after the item-provider-factory hook, so the hook cannot replace it. |
| `isDirty`, `doSave`, `isSaveAsAllowed` | different answers for some inputs | A resource that is not a file has nothing to save, and Save As would point it at one. |
| the contributor's `createUndoAction` | a different `UndoAction` | It is EMF's own hook, but the template generates no override to change. |

None of this is specific to us. Any tool with its own command stack (transactions, recording, collaboration), its own
storage, or its own undo semantics meets the same four walls.

## Proposed hooks

All of them are standard JET includes. "Insert" uses `fail="silent"`; "override" uses `fail="alternative"` with
EMF's current text as the alternative.

| Include | Kind | Where |
|---|---|---|
| `Editor/commandStack.insert.javajetinc` | insert | before the command stack is built. EMF's two constructions (plain, and the anonymous subclass that cancels live validation) now say `new <%=_CommandStack%>()`, with `_CommandStack` initialized to `"BasicCommandStack"`. An insert that sets it to a subclass changes both, so nobody copies the live-validation subclass to change its superclass. |
| `Editor/addReflectiveItemProviderAdapterFactory.override.javajetinc` | override | the `ReflectiveItemProviderAdapterFactory` line in `initializeEditingDomain`. |
| `Editor/importReflectiveItemProviderAdapterFactory.override.javajetinc` | override | that factory's import, so an extender who replaces the factory can drop it. A separate hook because the import comes from the template's literal import block. Taking it from the import manager instead would move it into the computed-import block and change everyone's output. |
| `Editor/isDirty.insert.javajetinc` | insert | at the start of `isDirty`'s body. |
| `Editor/doSave.insert.javajetinc` | insert | at the start of `doSave`'s body. |
| `Editor/isSaveAsAllowed.override.javajetinc` | override | the whole `isSaveAsAllowed` method, comment included, since its comment says it always returns true. |
| `Editor/members.insert.javajetinc` | insert | before the editor class's closing brace. |
| `ActionBarContributor/members.insert.javajetinc` | insert | before the contributor class's closing brace. |

The manifest needs no hook. `editorPluginVariables` on the GenModel already adds bundles to the editor's
`Require-Bundle`.

The patch is `editor-template-hooks.patch`: fifteen added lines and two changed ones across the two templates, against master as fetched on
2026-11-21. Master's two templates differ from 2.43.0's only in the copyright years of their own header comment, which
they never emit, so the patch applies to both.

## How it was checked

All of this was run against `org.eclipse.emf.codegen.ecore` 2.43.0. The patch was applied to its templates,
which were compiled with `JETCompiler` and run through the generator, generating the Extended Library example's
editor plug-in:

- **Without any include file**, every generated file is byte-identical to the 2.43.0 output. The same holds with
  `decoration="Live"`, which takes the anonymous-subclass branch.
- **With only the include files in `example/`**, the generated editor and contributor are the ones our tool needs,
  member for member. With live validation, the cancelling subclass extends the named stack. Those include files are
  the worked example of the use case above.
- The application of the patch is strict: a hunk whose context does not match exactly is a failure, not a fuzzy
  apply.

Four deliberate breakages were each caught by the check meant for them:
- a changed default in the patch broke byte-identity;
- a missing example include broke sufficiency;
- a missing import override left an unused import;
- a context line that no longer matches was refused at the line it names.

The checks are tests in our repository. They need EMF's template sources and the generator, and nothing from a running
Eclipse.

## Related, not part of this proposal

Two things we met on the way, for the record.

**Headless, a genmodel's dynamic templates produce nothing.** Outside a running Eclipse, `JETEmitter` compiles
nothing. With the genmodel's `dynamicTemplates` off, `templateDirectory` is simply ignored and the precompiled
templates generate. With it on, `GenModelGeneratorAdapterFactory.initialize` copies it into the generator's options,
`AbstractGeneratorAdapter.setStaticTemplateClass` then skips the precompiled class, and `JETEmitter.generate`
returns `""` when it has nothing to run. On 2.43.0 that wrote empty files, and generating in place JMerge emptied an
existing editor of every `@generated` member (59,448 bytes to 5,825), with no message. A log line would not be
enough there; `generate` throwing, or the adapter falling back to the precompiled class with a warning, would. (An
earlier draft of this paragraph said the precompiled class was used in both cases; that holds only with
`dynamicTemplates` off.) We worked around the whole thing by precompiling, which needed a workaround of its own. `JETCompiler` validates the `jet` directive's package and class through JDT. JDT checks each name against
the Eclipse workspace, which headless throws "Workspace is already closed or not ready yet". A log line when a
genmodel asks for dynamic templates outside Eclipse would have saved us an afternoon.

**`JETCompiler` and JDT's workspace.** As above: compiling templates headless fails on the `jet` directive's package
and class names, and works with those attributes withheld from the directive and set on the skeleton after parsing.
