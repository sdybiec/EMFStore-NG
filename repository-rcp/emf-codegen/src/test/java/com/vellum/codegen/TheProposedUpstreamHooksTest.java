package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenPackageGeneratorAdapter;
import org.eclipse.emf.codegen.jet.JETEmitter;
import org.eclipse.emf.common.notify.Adapter;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hooks proposed to EMF ({@code docs/upstream/emf-editor-template-hooks}) are <b>neutral</b> and
 * <b>sufficient</b>, which is the whole case the proposal makes.
 *
 * <ul>
 *   <li><b>Neutral:</b> EMF 2.43's two editor templates with the patch applied, and no include files, generate EMF's
 *       editor plug-in byte for byte. Nobody who does not use a hook sees a difference.</li>
 *   <li><b>Sufficient:</b> the same patched templates plus only the proposal's example include files generate the
 *       sample's Vellum-aware editor and contributor, member for member. With the hooks in EMF, this repository's
 *       template copies would go and only include files would remain.</li>
 *   <li><b>No manifest hook is needed:</b> EMF's existing {@code editorPluginVariables} puts the two bundles in the
 *       editor's {@code Require-Bundle}.</li>
 * </ul>
 *
 * <p>The patch is applied strictly: every hunk must match its context exactly where it says, so a patch that drifts
 * from the templates fails here rather than being applied somewhere nearby. It is written against EMF master, whose
 * two templates differ from 2.43's only in the copyright years of their own header comment, which they never emit.
 * The patched templates are compiled the way {@link TemplateCompiler} compiles this module's, then by javac, and run
 * through EMF's generator by an adapter that loads them.
 */
@Tag("docs")
class TheProposedUpstreamHooksTest {

    private static final Path PROPOSAL = Path.of("../../docs/upstream/emf-editor-template-hooks");
    private static final String EMF_TEMPLATES = "plugins/org.eclipse.emf.codegen.ecore/templates/";
    private static final String PRESENTATION = "src/org/eclipse/emf/examples/extlibrary/presentation/";
    private static final Path SAMPLE = Path.of("../org.eclipse.emf.examples.library.editor");

    @Test
    void withoutIncludeFilesThePatchedTemplatesGenerateEmfsEditor(@TempDir Path work) throws Exception {
        Path templates = patchedTemplates(work, false);
        Map<String, String> expected = EditorGeneration.withEmf(work.resolve("emf"));
        Map<String, String> actual = generate(templates, work, "neutral");

        assertTrue(expected.containsKey(PRESENTATION + "EXTLibraryEditor.java"), "EMF generated no editor");
        assertEquals(expected.keySet(), actual.keySet());
        List<String> differing = expected.keySet().stream()
                .filter(file -> !expected.get(file).equals(actual.get(file))).toList();
        assertEquals(List.of(), differing, "files the patched templates generate differently from EMF's");
    }

    @Test
    void withTheExampleIncludesThePatchedTemplatesGenerateTheSamplesEditor(@TempDir Path work) throws Exception {
        Path templates = patchedTemplates(work, true);
        Map<String, String> generated = generate(templates, work, "sufficient");
        for (String file : List.of("EXTLibraryEditor.java", "EXTLibraryActionBarContributor.java")) {
            TheSwitchOnGeneratesTheSampleEditorTest.JavaShape expected = TheSwitchOnGeneratesTheSampleEditorTest
                    .JavaShape.of(Files.readString(SAMPLE.resolve(PRESENTATION + file), StandardCharsets.ISO_8859_1));
            TheSwitchOnGeneratesTheSampleEditorTest.JavaShape actual =
                    TheSwitchOnGeneratesTheSampleEditorTest.JavaShape.of(generated.get(PRESENTATION + file));
            assertTrue(expected.members().size() >= 15, file + ": parsed almost nothing from the sample");
            assertEquals(expected.imports(), actual.imports(), file + ": imports");
            assertEquals(expected.members(), actual.members(), file + ": members");
        }
    }

    /**
     * The command-stack hook names the class once for both of EMF's constructions, so with live validation the
     * validation-cancelling subclass extends the named stack, and nobody copies EMF's subclass to get it.
     */
    @Test
    void withLiveValidationTheCancellingSubclassExtendsTheNamedStack(@TempDir Path work) throws Exception {
        java.util.function.Consumer<org.eclipse.emf.codegen.ecore.genmodel.GenModel> live =
                genModel -> genModel.setDecoration(org.eclipse.emf.codegen.ecore.genmodel.GenDecoration.LIVE);
        String editor = PRESENTATION + "EXTLibraryEditor.java";

        Map<String, String> emf = EditorGeneration.withEmf(live, work.resolve("emf"));
        Map<String, String> neutral = generate(patchedTemplates(work.resolve("n"), false), work, "liveneutral", live);
        assertTrue(emf.get(editor).contains("DiagnosticDecorator.cancel(editingDomain);"), "EMF generated no live stack");
        assertEquals(emf, neutral, "with live validation and no include files, the patched templates are not EMF's");

        String sufficient = generate(patchedTemplates(work.resolve("s"), true), work, "livesufficient", live)
                .get(editor);
        String stack = sufficient.substring(sufficient.indexOf("BasicCommandStack commandStack ="),
                sufficient.indexOf("commandStack.addCommandStackListener"));
        assertTrue(stack.contains("new VellumCommandStack()") && stack.contains("DiagnosticDecorator.cancel(editingDomain);")
                && !stack.contains("new BasicCommandStack"), stack);
    }

    @Test
    void editorPluginVariablesAlreadyPutTheBundlesInTheManifest(@TempDir Path out) {
        String manifest = EditorGeneration.withEmf(genModel -> genModel.getEditorPluginVariables()
                .addAll(List.of("com.humanfactor.emf.repository-clientkit-emf", "com.vellum.emf.ui")), out)
                .get("META-INF/MANIFEST.MF");
        assertTrue(manifest.contains("\n com.humanfactor.emf.repository-clientkit-emf;visibility:=reexport,"), manifest);
        assertTrue(manifest.contains("\n com.vellum.emf.ui;visibility:=reexport,"), manifest);
    }

    // -------------------------------------------------------------------------------------------------------------

    /** EMF 2.43's editor templates with the proposal's patch applied, and optionally its example includes. */
    private static Path patchedTemplates(Path work, boolean withIncludes) throws IOException {
        Path templates = work.resolve("templates");
        Map<String, String> patched = Patch.apply(Files.readString(PROPOSAL.resolve("editor-template-hooks.patch")),
                file -> emfTemplate(file.substring(EMF_TEMPLATES.length())));
        assertEquals(2, patched.size(), "the patch changes " + patched.keySet());
        for (Map.Entry<String, String> file : patched.entrySet()) {
            Path target = templates.resolve(file.getKey().substring(EMF_TEMPLATES.length()));
            Files.createDirectories(target.getParent());
            Files.writeString(target, file.getValue(), StandardCharsets.UTF_8);
        }
        if (withIncludes) {
            Path example = PROPOSAL.resolve("example");
            try (Stream<Path> files = Files.walk(example)) {
                for (Path include : files.filter(Files::isRegularFile).toList()) {
                    Path target = templates.resolve(example.relativize(include).toString());
                    Files.createDirectories(target.getParent());
                    Files.copy(include, target);
                }
            }
        }
        return templates;
    }

    private static String emfTemplate(String relative) {
        try (InputStream in = TemplateCompiler.class.getResourceAsStream("/templates/" + relative)) {
            if (in == null) {
                throw new IllegalStateException("no " + relative + " in EMF's jar");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static Map<String, String> generate(Path templates, Path work, String name) throws Exception {
        return generate(templates, work, name, genModel -> { });
    }

    /** Compiles {@code templates}' two editor templates and generates the sample editor through them. */
    private static Map<String, String> generate(Path templates, Path work, String name,
                                                java.util.function.Consumer<org.eclipse.emf.codegen.ecore.genmodel.GenModel> configure)
            throws Exception {
        String pkg = "com.vellum.codegen.proposed." + name;
        Path sources = work.resolve(name + "-src");
        Path classes = work.resolve(name + "-classes");
        Files.createDirectories(classes);
        List<String> files = new ArrayList<>();
        for (String[] template : new String[][] {{"editor/Editor.javajet", "Editor"},
                {"editor/ActionBarContributor.javajet", "ActionBarContributor"}}) {
            Path source = sources.resolve(pkg.replace('.', '/')).resolve(template[1] + ".java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, TemplateCompiler.compile(templates, template[0], pkg), StandardCharsets.UTF_8);
            files.add(source.toString());
        }
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        List<String> args = new ArrayList<>(List.of("-nowarn", "-proc:none", "-d", classes.toString(),
                "-classpath", System.getProperty("java.class.path")));
        args.addAll(files);
        assertEquals(0, javac.run(null, null, null, args.toArray(String[]::new)), "the patched templates' Java "
                + "did not compile");
        URLClassLoader loader = new URLClassLoader(new java.net.URL[] {classes.toUri().toURL()},
                TheProposedUpstreamHooksTest.class.getClassLoader());
        try {
            GeneratorAdapterFactory.Descriptor factory = () -> new ProposedHooksFactory(loader, pkg);
            return EditorGeneration.generate(factory, configure, work.resolve(name + "-out"));
        } finally {
            loader.close();
        }
    }

    /** EMF's factory, with the editor and contributor templates taken from {@code loader}'s {@code pkg}. */
    private static final class ProposedHooksFactory extends GenModelGeneratorAdapterFactory {

        private final ClassLoader loader;
        private final String pkg;

        ProposedHooksFactory(ClassLoader loader, String pkg) {
            this.loader = loader;
            this.pkg = pkg;
        }

        @Override
        public Adapter createGenPackageAdapter() {
            if (genPackageGeneratorAdapter == null) {
                genPackageGeneratorAdapter = new GenPackageGeneratorAdapter(this) {
                    @Override
                    protected JETEmitterDescriptor[] getJETEmitterDescriptors() {
                        JETEmitterDescriptor[] descriptors = super.getJETEmitterDescriptors().clone();
                        descriptors[EDITOR_ID] = new JETEmitterDescriptor("editor/Editor.javajet", pkg + ".Editor");
                        descriptors[ACTION_BAR_CONTRIBUTOR_ID] = new JETEmitterDescriptor(
                                "editor/ActionBarContributor.javajet", pkg + ".ActionBarContributor");
                        return descriptors;
                    }

                    @Override
                    protected void setStaticTemplateClass(JETEmitter emitter, String className) {
                        if (!className.startsWith(pkg + ".")) {
                            super.setStaticTemplateClass(emitter, className);
                            return;
                        }
                        try {
                            Method generate = loader.loadClass(className).getDeclaredMethod("generate", Object.class);
                            emitter.setMethod(generate);
                        } catch (ReflectiveOperationException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                };
            }
            return genPackageGeneratorAdapter;
        }
    }

    /** A strict unified-diff applier: each hunk must match exactly at the line it names. */
    static final class Patch {

        private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@");

        static Map<String, String> apply(String patch, java.util.function.Function<String, String> original) {
            Map<String, String> result = new TreeMap<>();
            List<String> lines = List.of(patch.split("\n", -1));
            int i = 0;
            while (i < lines.size()) {
                if (!lines.get(i).startsWith("--- a/")) {
                    i++;
                    continue;
                }
                String file = lines.get(i).substring("--- a/".length()).trim();
                i += 2; // the +++ line
                String text = original.apply(file);
                boolean endsWithNewline = text.endsWith("\n");
                List<String> source = new ArrayList<>(List.of((endsWithNewline
                        ? text.substring(0, text.length() - 1) : text).split("\n", -1)));
                List<String> out = new ArrayList<>();
                int consumed = 0;
                while (i < lines.size() && lines.get(i).startsWith("@@")) {
                    Matcher hunk = HUNK.matcher(lines.get(i));
                    if (!hunk.find()) {
                        throw new IllegalArgumentException("bad hunk header: " + lines.get(i));
                    }
                    int start = Integer.parseInt(hunk.group(1)) - 1;
                    out.addAll(source.subList(consumed, start));
                    int at = start;
                    i++;
                    while (i < lines.size() && !lines.get(i).startsWith("@@") && !lines.get(i).startsWith("--- a/")) {
                        String line = lines.get(i++);
                        if (line.startsWith("\\")) {
                            continue;
                        }
                        if (line.isEmpty() && i == lines.size()) {
                            break;
                        }
                        char kind = line.charAt(0);
                        String body = line.substring(1);
                        if (kind == '+') {
                            out.add(body);
                            continue;
                        }
                        if (!source.get(at).equals(body)) {
                            throw new IllegalArgumentException(file + ":" + (at + 1) + ": the patch expects\n  " + body
                                    + "\nbut the template has\n  " + source.get(at));
                        }
                        if (kind == ' ') {
                            out.add(body);
                        }
                        at++;
                    }
                    consumed = at;
                }
                out.addAll(source.subList(consumed, source.size()));
                result.put(file, String.join("\n", out) + (endsWithNewline ? "\n" : ""));
            }
            return result;
        }
    }
}
