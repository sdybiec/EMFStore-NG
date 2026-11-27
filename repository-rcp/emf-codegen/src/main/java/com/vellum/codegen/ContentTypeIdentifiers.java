package com.vellum.codegen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelPackage;
import org.eclipse.emf.codegen.ecore.genmodel.GenPackage;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

/**
 * Gives every package in a genmodel that needs a content type ({@link ContentTypeRequirement}) and names none a
 * {@code contentTypeIdentifier}: the package's qualified Java name, which is unique to it and, containing a dot, is
 * taken by EMF as already qualified. Run once on a genmodel adopting the Vellum templates; regenerating then writes the
 * content type into the model plug-in and binds the editor to it.
 *
 * <pre>
 * java -cp &lt;this module and EMF codegen&gt; com.vellum.codegen.ContentTypeIdentifiers [--dry-run] my.genmodel ...
 * </pre>
 *
 * <h2>An edit, not a save</h2>
 * EMF can load a genmodel and save it, and the save is not the file: EMF writes attributes in model order, so a
 * genmodel edited by hand comes back reordered, and this repository's own sample does (its {@code dynamicTemplates} and
 * {@code templateDirectory} were added at the end of the tag). So EMF decides what each package needs, and the file is
 * edited as text: one attribute inserted into each package's start tag, where EMF itself writes it, before
 * {@code ecorePackage}. Nothing else in the file changes. The result is loaded again and checked before it is written;
 * a file whose tags do not line up with its packages is left alone and reported.
 */
public final class ContentTypeIdentifiers {

    /** A package's start tag: a top-level or nested one, in the order the file holds them. */
    private static final Pattern PACKAGE_TAG = Pattern.compile("<(genPackages|nestedGenPackages)\\b[^>]*>");
    private static final Pattern ECORE_PACKAGE = Pattern.compile("\\becorePackage=");

    private ContentTypeIdentifiers() {
    }

    /**
     * What {@link #fill} would give each package: package name to identifier, in file order; empty when every package
     * that needs one names one.
     */
    public static Map<String, String> proposed(Path genmodel) {
        Map<String, String> proposed = new LinkedHashMap<>();
        for (GenPackage genPackage : ContentTypeRequirement.missing(load(genmodel))) {
            proposed.put(genPackage.getPackageName(), identifierFor(genPackage));
        }
        return proposed;
    }

    /** The identifier given to {@code genPackage}: its qualified Java package name. */
    public static String identifierFor(GenPackage genPackage) {
        return genPackage.getQualifiedPackageName();
    }

    /**
     * {@code genmodel}'s text with an identifier inserted for every package that needs one, or the text unchanged when
     * none does.
     *
     * @throws IllegalStateException when the file's package tags do not line up with its packages, or the edited text
     *                               does not load back with every identifier in place
     */
    public static String fill(Path genmodel) throws IOException {
        String text = Files.readString(genmodel, StandardCharsets.UTF_8);
        List<GenPackage> packages = ContentTypeRequirement.packages(load(genmodel));
        List<int[]> tags = new ArrayList<>();
        Matcher tag = PACKAGE_TAG.matcher(text);
        while (tag.find()) {
            tags.add(new int[] {tag.start(), tag.end()});
        }
        if (tags.size() != packages.size()) {
            throw new IllegalStateException(genmodel + " holds " + tags.size() + " package tags for " + packages.size()
                    + " packages, so they cannot be matched up; set contentTypeIdentifier by hand");
        }
        StringBuilder edited = new StringBuilder(text);
        for (int index = packages.size() - 1; index >= 0; index--) { // from the end, so earlier offsets stay true
            GenPackage genPackage = packages.get(index);
            String identifier = genPackage.getContentTypeIdentifier();
            if (!ContentTypeRequirement.needsContentType(genPackage) || (identifier != null && !identifier.isEmpty())) {
                continue;
            }
            String start = text.substring(tags.get(index)[0], tags.get(index)[1]);
            if (start.contains("contentTypeIdentifier=")) {
                throw new IllegalStateException(genmodel + ": the tag for " + genPackage.getPackageName()
                        + " already has a contentTypeIdentifier attribute, though EMF reads none");
            }
            Matcher ecorePackage = ECORE_PACKAGE.matcher(start);
            String attribute = "contentTypeIdentifier=\"" + identifierFor(genPackage) + "\"";
            int at = ecorePackage.find() ? tags.get(index)[0] + ecorePackage.start() : -1;
            if (at < 0) {
                throw new IllegalStateException(genmodel + ": the tag for " + genPackage.getPackageName()
                        + " has no ecorePackage attribute to place the identifier before");
            }
            edited.insert(at, attribute + " ");
        }
        return edited.toString();
    }

    /** Fills {@code genmodel} in place; returns what it gave, empty when it wrote nothing. */
    public static Map<String, String> write(Path genmodel) throws IOException {
        Map<String, String> proposed = proposed(genmodel);
        if (proposed.isEmpty()) {
            return proposed;
        }
        String edited = fill(genmodel);
        Path check = Files.createTempFile(genmodel.toAbsolutePath().getParent(), ".content-type-check", ".genmodel");
        try {
            Files.writeString(check, edited, StandardCharsets.UTF_8);
            List<GenPackage> stillMissing = ContentTypeRequirement.missing(load(check));
            if (!stillMissing.isEmpty()) {
                throw new IllegalStateException(genmodel + " did not load back with every identifier in place; left as"
                        + " it was. Still missing: " + ContentTypeRequirement.refusal(stillMissing));
            }
        } finally {
            Files.deleteIfExists(check);
        }
        Files.writeString(genmodel, edited, StandardCharsets.UTF_8);
        return proposed;
    }

    /** Loads {@code genmodel} with its Ecore models, as the generator does, without an Eclipse workspace. */
    static GenModel load(Path genmodel) {
        ResourceSet resources = new ResourceSetImpl();
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        resources.getResourceFactoryRegistry().getExtensionToFactoryMap()
                .put("genmodel", new EcoreResourceFactoryImpl());
        resources.getPackageRegistry().put(EcorePackage.eNS_URI, EcorePackage.eINSTANCE);
        resources.getPackageRegistry().put(GenModelPackage.eNS_URI, GenModelPackage.eINSTANCE);
        return (GenModel) resources
                .getResource(URI.createFileURI(genmodel.toAbsolutePath().normalize().toString()), true)
                .getContents().get(0);
    }

    /** Fills each genmodel named, or with {@code --dry-run} says what it would give and writes nothing. */
    public static void main(String[] args) throws IOException {
        boolean dryRun = false;
        List<Path> genmodels = new ArrayList<>();
        for (String arg : args) {
            if ("--dry-run".equals(arg)) {
                dryRun = true;
            } else {
                genmodels.add(Path.of(arg));
            }
        }
        if (genmodels.isEmpty()) {
            System.err.println("usage: ContentTypeIdentifiers [--dry-run] <genmodel> ...");
            System.exit(2);
        }
        for (Path genmodel : genmodels) {
            Map<String, String> given = dryRun ? proposed(genmodel) : write(genmodel);
            if (given.isEmpty()) {
                System.out.println(genmodel + ": every package that needs a content type names one");
            }
            String verb = dryRun ? "would get" : "now has";
            given.forEach((name, identifier) -> System.out.println(genmodel + ": " + name + " " + verb
                    + " contentTypeIdentifier=\"" + identifier + "\""));
        }
    }
}
