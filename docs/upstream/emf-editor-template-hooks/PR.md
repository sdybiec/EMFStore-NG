# Add include hooks to the editor templates

Implements #120.

`Editor.javajet` has one extension point (`Editor/addItemProviderFactories`) and `ActionBarContributor.javajet` has none, so a tool that needs a generated editor to differ in a few places has to copy both templates and keep re-syncing them with EMF. This adds eight include points in the style of the existing one, so a template directory can hold only include files:

| Include | Kind | Where |
|---|---|---|
| `Editor/commandStack.insert.javajetinc` | insert | before the command stack is built. Both constructions (plain, and the anonymous subclass that cancels live validation) now say `new <%=_CommandStack%>()`, initialized to `"BasicCommandStack"`, so an insert that names a subclass changes both. |
| `Editor/addReflectiveItemProviderAdapterFactory.override.javajetinc` | override | the `ReflectiveItemProviderAdapterFactory` line in `initializeEditingDomain` |
| `Editor/importReflectiveItemProviderAdapterFactory.override.javajetinc` | override | that factory's import, from the template's literal import block |
| `Editor/isDirty.insert.javajetinc` | insert | start of `isDirty` |
| `Editor/doSave.insert.javajetinc` | insert | start of `doSave` |
| `Editor/isSaveAsAllowed.override.javajetinc` | override | the whole `isSaveAsAllowed` method, comment included |
| `Editor/members.insert.javajetinc` | insert | before the editor class's closing brace |
| `ActionBarContributor/members.insert.javajetinc` | insert | before the contributor class's closing brace |

Each is invisible when its include file is absent.

`Editor.java` and `ActionBarContributor.java` are regenerated from the changed templates. Most of `Editor.java`'s diff is JET renumbering its `TEXT_` constants after the inserted includes.

**How it was checked**

- Compiling master's templates outside Eclipse with `JETCompiler` reproduces the committed `Editor.java`, `ActionBarContributor.java`, `ModelWizard.java` and `Class.java` byte for byte. The regenerated files come from that same compile.
- Generating the Extended Library example's editor plug-in with the regenerated classes gives byte-identical output to master's, both plain and with `decoration="Live"`, which takes the live-validation branch.
- Earlier, on 2.43.0, with a set of include files only, the generated editor and contributor came out as the tool in #120 needs them. That included the live-validation subclass extending the named stack.
