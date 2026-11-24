package com.vellum.codegen;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.codegen.jet.JETCompiler;
import org.eclipse.emf.codegen.jet.JETException;
import org.eclipse.emf.codegen.jet.JETMark;

/**
 * Compiles the Vellum editor templates to Java, the way EMF compiles its own: with {@link JETCompiler}, on a template
 * path whose first entry is this module's {@code templates/} and whose second is EMF's, so an include file resolves
 * from here first and {@code Header.javajetinc} still resolves from EMF.
 *
 * <p><b>Why precompiled as well.</b> The sample genmodel names {@code templates/} as its template directory, and the
 * codegen plugin compiles it headless from Cambium {@code 1a72d21}, which is how {@code -Pemf-regen} regenerates the
 * sample. These classes are the other route, for a build that takes the templates as a library rather than a
 * directory: the generator adapters here name them ({@link VellumEditorTemplates}), and plain EMF needs no compiler
 * to run them.
 *
 * <p><b>Only the package changes.</b> The template copies keep EMF's {@code jet} directive, package included, so the
 * drift guard can compare them line for line with EMF's. The package is replaced here, on the skeleton, because a
 * class in EMF's own package would be shadowed by the one in EMF's jar.
 *
 * <p>Run {@code main} with this module's directory to rewrite the committed Java; {@code TheCompiledTemplatesAreFreshTest}
 * fails until it has been run after a template change.
 */
public final class TemplateCompiler {

    /** The package the compiled templates go in. */
    public static final String PACKAGE = "com.vellum.codegen.templates.editor";

    /** Each template, relative to {@code templates/}, and the class it compiles to. */
    public static final List<String[]> TEMPLATES = List.of(
            new String[] {"editor/Editor.javajet", "Editor"},
            new String[] {"editor/ActionBarContributor.javajet", "ActionBarContributor"},
            new String[] {"editor/manifest.mfjet", "ManifestMF"});

    private TemplateCompiler() {
    }

    /** The Java {@code template} compiles to, with this module's templates at {@code templates}. */
    public static String compile(Path templates, String template) throws JETException {
        return compile(templates, template, PACKAGE);
    }

    /** As {@link #compile(Path, String)}, into {@code packageName}. */
    public static String compile(Path templates, String template, String packageName) throws JETException {
        String[] path = {templates.toUri().toString(), emfTemplates()};
        HeadlessJETCompiler compiler = new HeadlessJETCompiler(path, template);
        compiler.parse();
        compiler.getSkeleton().setPackageName(packageName);
        compiler.getSkeleton().setClassName(compiler.className);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        compiler.generate(out);
        return out.toString(StandardCharsets.UTF_8);
    }

    /**
     * A {@link JETCompiler} that does not hand the {@code jet} directive's package and class to JDT. EMF validates both
     * through JDT, and JDT checks each name against the Eclipse workspace, which does not exist headless. They are set
     * on the skeleton after parsing instead: the package is {@link #PACKAGE} and the class is the directive's own.
     */
    private static final class HeadlessJETCompiler extends JETCompiler {

        String className;

        HeadlessJETCompiler(String[] path, String template) throws JETException {
            super(path, template, StandardCharsets.UTF_8.name());
        }

        @Override
        public void handleDirective(String directive, JETMark start, JETMark stop, Map<String, String> attributes)
                throws JETException {
            if ("jet".equals(directive)) {
                Map<String, String> withoutNames = new HashMap<>(attributes);
                withoutNames.remove("package");
                className = withoutNames.remove("class");
                super.handleDirective(directive, start, stop, withoutNames);
                return;
            }
            super.handleDirective(directive, start, stop, attributes);
        }
    }

    /** Where the Java for {@code className} is committed, under {@code module}. */
    public static Path source(Path module, String className) {
        return module.resolve("src/main/java").resolve(PACKAGE.replace('.', '/')).resolve(className + ".java");
    }

    /** EMF 2.43's own {@code templates/} directory, inside the codegen.ecore jar, as a URI. */
    public static String emfTemplates() {
        URL header = TemplateCompiler.class.getResource("/templates/Header.javajetinc");
        if (header == null) {
            throw new IllegalStateException("EMF's templates are not on the classpath: no /templates/Header.javajetinc");
        }
        String uri = header.toString();
        return uri.substring(0, uri.length() - "Header.javajetinc".length());
    }

    /** Rewrites the committed Java from the templates. The one argument is this module's directory. */
    public static void main(String[] args) throws JETException, IOException {
        Path module = Path.of(args.length == 0 ? "." : args[0]).toAbsolutePath().normalize();
        for (String[] template : TEMPLATES) {
            Path target = source(module, template[1]);
            Files.createDirectories(target.getParent());
            Files.writeString(target, compile(module.resolve("templates"), template[0]), StandardCharsets.UTF_8);
            System.out.println("wrote " + module.relativize(target));
        }
    }
}
