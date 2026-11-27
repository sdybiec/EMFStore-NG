# Making a generated EMF editor Vellum-aware

For a metamodel owner whose EMF editor is generated from a `.genmodel`, and who wants it to edit models in the
Vellum Workbench. The why, and how it was built and checked, is in the design note
[`vellum-aware-generated-editor.md`](design/vellum-aware-generated-editor.md). This page is the how.

You turn one switch on in the genmodel and regenerate through Vellum's editor templates. The editor that comes out
is accepted by the workbench without hand edits, and is right about saving in any host. With the switch off, the
same templates generate EMF's own editor, byte for byte.

## What changes in your editor

The templates change four things in the generated editor plug-in, and nothing else.

| Where | Change | Why |
|---|---|---|
| `initializeEditingDomain` | `VellumCommandStack`, not `BasicCommandStack` | A plain stack cannot say where a user action begins and ends. The workbench refuses an editor without it (`UnsupportedCommandStackException`), because the change package it would record is wrong in ways nothing can detect, and opens the model in the reflective editor instead, saying why on the status line and in the Error Log. With live validation on, the validation-cancelling subclass extends `VellumCommandStack` instead. |
| `initializeEditingDomain` | `VellumReflectiveItemProviderAdapterFactory`, not EMF's reflective factory | EMF's crashes on feature-map rows of types with no generated item providers. |
| `isDirty`, `doSave`, `isSaveAsAllowed`, and a new `isVellumModel` | Not dirty, nothing to save, and no Save As, on a `vellum:` input | A Vellum model has no file. Its edits are recorded as they are made. Save As would point the live model at a file. |
| the action-bar contributor's `createUndoAction` | returns `VellumUndoAction` | Edit ▸ Undo says which of its three outcomes an undo will have. |
| the editor's `MANIFEST.MF` | requires `com.humanfactor.emf.repository-clientkit-emf` and `com.vellum.emf.ui` | The classes above. Neither bundle needs the Vellum Workbench, so the editor still runs outside it. |

Everything else Vellum needs is done from outside the editor and needs nothing from you: the `vellum:` resource
factory, recording, one kind of editor per model, presence, labels, and closing editors when a project is removed.

## 1. Turn the switch on

Add one annotation to the genmodel's root `GenModel` element, before `<foreignModel>`:

```xml
<genAnnotations source="http://humanfactor.com/vellum/codegen">
  <details key="editor" value="vellum"/>
</genAnnotations>
```

Any other value, or no annotation, leaves the templates generating EMF's editor. The Extended Library sample does
exactly this, in `repository-rcp/org.eclipse.emf.examples.library/model/extlibrary.genmodel`.

## 2. Generate with the Vellum templates

The templates are in `repository-rcp/emf-codegen/templates/`. There are two ways to reach them. The template
directory works in the IDE and in Maven alike. The precompiled factory suits a build that should take the templates
as a library.

### A template directory, in the IDE and in Maven

Copy `repository-rcp/emf-codegen/templates/` into a project of yours, and set two attributes on the genmodel's root
element:

```xml
dynamicTemplates="true" templateDirectory="/my.project/templates"
```

**In the Eclipse IDE**, then **Generate Editor Code** as usual. EMF compiles the templates as it generates. The
include files read nothing but `genModel`, so they need nothing else on the template classpath.

**In Maven**, `emf-codegen-maven-plugin` compiles them the same way, the directory first and EMF's own templates
after. Map the template directory's project, since outside Eclipse there is no workspace:

```xml
<plugin>
  <groupId>com.humanfactor.emf</groupId>
  <artifactId>emf-codegen-maven-plugin</artifactId>
  <version>4.2.3-SNAPSHOT</version>
  <executions>
    <execution>
      <goals><goal>generate</goal></goals>
      <configuration>
        <genmodel>${project.basedir}/model/my.genmodel</genmodel>
        <projectTypes>EDITOR</projectTypes>
        <editorOutputDirectory>${project.basedir}/../my.model.editor/src</editorOutputDirectory>
        <addCompileSourceRoot>false</addCompileSourceRoot>
        <uriMappings>
          <property>
            <name>platform:/resource/my.project/</name>
            <value>file:/path/to/my.project/</value>
          </property>
        </uriMappings>
      </configuration>
    </execution>
  </executions>
</plugin>
```

- **The plugin version matters.** The plugin compiles a genmodel's dynamic templates from Cambium `1a72d21` on.
  Before that, from `665646e5`, it refused such a genmodel, and before that it generated every template as an empty
  string with a successful build. In place, JMerge then emptied your editor of every `@generated` member. This
  repository vendors `ca54028` as `4.2.3-SNAPSHOT` ([`third-party/m2`](../third-party/m2/README.md)).
- **Both URIs in the mapping end in `/`**, or EMF does not treat it as covering the directory. An unmapped template
  directory is refused before anything is written.
- **A template that does not compile fails the run**, naming the template and the compiler's message, before anything
  is written.
- **Model and edit tiers are unaffected.** The directory holds only the editor's templates, so the model and edit
  tiers generate from EMF's own, and one execution can name `MODEL,EDIT,EDITOR`.
- **Regenerate in place** (into the editor bundle's `src`), so JMerge keeps your own `@generated NOT` members.

This repository regenerates its sample this way: `-Pemf-regen` in `repository-rcp/emf-codegen/pom.xml`, whose
genmodel names `/emf-codegen/templates` and whose profile maps it. `RegeneratingTheSampleChangesNothingTest` runs the
same generation and holds the sample to it.

**Not run in an IDE.** Every check in this repository is headless. The IDE route is EMF's own, documented feature,
and the Maven route compiles what it would compile, but nothing has generated this editor in an IDE.

### The precompiled factory, in Maven

The same templates also ship compiled, with a generator adapter factory that names the classes:
`com.vellum.codegen.VellumGeneratorAdapterFactory`, in the `repository-rcp/emf-codegen` module.
`emf-codegen-maven-plugin` generates through it with its `generatorAdapterFactories` parameter. Use this when the
templates should come from a dependency rather than a directory in your build.

That module is not published anywhere, so install it once:

```sh
mvn -f repository-rcp/emf-codegen/pom.xml install
```

Then, in the build that generates your editor, add it as a dependency of the plugin and name the factory:

```xml
<plugin>
  <groupId>com.humanfactor.emf</groupId>
  <artifactId>emf-codegen-maven-plugin</artifactId>
  <version>4.2.3-SNAPSHOT</version>
  <dependencies>
    <dependency>
      <groupId>com.vellum.tools</groupId>
      <artifactId>emf-codegen</artifactId>
      <version>0.1.0-SNAPSHOT</version>
      <!-- the plugin brings EMF itself; this keeps the plugin's the only EMF in play -->
      <exclusions>
        <exclusion><groupId>*</groupId><artifactId>*</artifactId></exclusion>
      </exclusions>
    </dependency>
  </dependencies>
  <executions>
    <execution>
      <goals><goal>generate</goal></goals>
      <configuration>
        <genmodel>${project.basedir}/model/my.genmodel</genmodel>
        <projectTypes>EDITOR</projectTypes>
        <editorOutputDirectory>${project.basedir}/../my.model.editor/src</editorOutputDirectory>
        <addCompileSourceRoot>false</addCompileSourceRoot>
        <generatorAdapterFactories>
          <factory>com.vellum.codegen.VellumGeneratorAdapterFactory</factory>
        </generatorAdapterFactories>
      </configuration>
    </execution>
  </executions>
</plugin>
```

- **The plugin version matters here too.** `generatorAdapterFactories` exists from Cambium `da9eea66` on. An older
  build only **warns**, and the build still succeeds:

  ```
  [WARNING] Parameter 'generatorAdapterFactories' is unknown for plugin 'emf-codegen-maven-plugin:4.2.0-SNAPSHOT:generate (default)'
  ```

  It then generates EMF's editor, which, through JMerge, removes any `@generated` Vellum members your editor already
  has. That line is from a run of the previous build with exactly this configuration. If you see it, stop and fix the
  plugin version.
- **The exclusion is a precaution.** Without it, the same configuration also worked here, since Maven resolves one
  version of each EMF artifact for the plugin. What breaks is a jar that bundles its own copy of EMF codegen
  classes: its factory is then not a `GeneratorAdapterFactory` as the plugin sees it, and the plugin refuses it.
- **Checked as written.** This configuration, in a separate project with the factory installed as above, generated
  the sample's editor with `VellumCommandStack` and `VellumUndoAction`.
- **With `dynamicTemplates` on the genmodel, the plugin compiles the template directory instead.** To use the factory
  on a genmodel that keeps the attribute for the IDE, set `<ignoreDynamicTemplates>true</ignoreDynamicTemplates>`;
  the build then generates from the factory's classes, with a warning.
- **Model and edit tiers are unaffected.** The factory changes only the editor's three templates, so it is safe to
  name it for `MODEL,EDIT,EDITOR` in one execution.

Both routes generate the same editor: a fresh generation of the sample through each is byte-identical, and
`TheSwitchOnGeneratesTheSampleEditorTest` holds the factory's to the sample.

## 3. Hand edits you already made

If your editor already carries the changes above as `@generated NOT` hand edits, JMerge keeps them and the
templates' output is never seen. To let the templates own them, change each to `@generated` **in the same change**
that turns the switch on, and regenerate. Text between `<!-- begin-user-doc -->` and `<!-- end-user-doc -->`
survives. The rest of each member's javadoc becomes the template's.

The sample did this for six members (`initializeEditingDomain`, `isDirty`, `isVellumModel`, `doSave`,
`isSaveAsAllowed`, and the contributor's `createUndoAction`). Its regenerated code was identical to the hand edits.

## 4. The manifest

EMF writes `META-INF/MANIFEST.MF` only when the editor plug-in has none. For a new editor the templates add the two
bundles. For an existing one, add them to `Require-Bundle` yourself:

```
 com.humanfactor.emf.repository-clientkit-emf,
 com.vellum.emf.ui
```

## 5. Check it

What "Vellum-aware" means is written down as `VellumEditorContract`, in the workbench test bundle
(`repository-rcp/com.vellum.workbench.tests`). It opens an editor directly on a `vellum:` input and reports, by
number, each item the editor breaks:
1. the command stack is a `VellumCommandStack`;
2. a type with no generated item provider is served by `VellumReflectiveItemProviderAdapterFactory`;
3. Undo is a `VellumUndoAction`;
4. after an edit, the editor is not dirty;
5. Save As is not allowed;
6. it offers its tree through `IViewerProvider`.

`TheGeneratedEditorKeepsTheVellumContractTest` runs it against the sample. To run it against your editor, add your
editor bundle to the workbench test runtime and copy that test, beside it in the same package, with your editor's
id and a model of your metamodel. `VellumEditorContract` is package-private there, a test fixture rather than API.
An empty list is a Vellum-aware editor.

If the workbench refuses your editor with `UnsupportedCommandStackException`, item 1 is the one missing: the switch
is off, the regeneration did not go through the Vellum factory, or an old `@generated NOT` `initializeEditingDomain`
is still in place.

## Keeping it generated

- **After changing a template** under `templates/`, recompile them (`-Pcompile-templates process-classes`) and
  regenerate. `TheCompiledTemplatesAreFreshTest` fails until the first is done.
- **The sample is held to its templates.** `RegeneratingTheSampleChangesNothingTest` regenerates the sample editor
  in place over a copy and fails if any Java file changes. In `mvn -f repository-rcp/emf-codegen/pom.xml verify`.
- **EMF upgrades are a re-sync.** The template copies are EMF 2.43's plus include lines only, and
  `TheEditorTemplatesAreEmfsPlusHooksTest` holds them to that in CI.
