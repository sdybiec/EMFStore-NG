package com.humanfactor.emf.repository.buildscan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * The module directories a Maven build declares, read from its POMs rather than discovered on disk.
 *
 * <h2>Why the POMs and not every {@code target/classes} on disk</h2>
 * {@code target/classes} outlives the build that made it. A module behind a profile that a developer built once
 * keeps its compiled output after the profile is switched off, and {@code mvn clean} does not reach it, because
 * cleaning is also something the reactor does only for the modules in it. A scan that walks the disk therefore
 * grades code the build it runs in did not compile, and the answers are about code that may no longer exist.
 *
 * <h2>Why the two methods are separate</h2>
 * {@link #declared} is "what the build at this POM builds by default": {@code /project/modules} only, followed
 * through aggregators. {@link #declaredInProfiles} is "what it builds only when asked": the modules listed inside a
 * {@code <profile>} of that one POM. A scan that runs in the default build asks the first. A scan that runs inside
 * a profile, about that profile's output, asks the second, and a default-build scan that must stay out of a
 * profile's output asks it to know what to leave alone.
 *
 * <p>Parsed rather than matched with a regular expression, because the difference between the two is structural:
 * a text search cannot tell a {@code <module>} under {@code <project>} from one under {@code <profile>}.
 */
public final class ReactorModules {

    private ReactorModules() {
    }

    /**
     * The module directories the POM in {@code dir} declares <b>outside any profile</b>, transitively: an
     * aggregator is listed and so are its children. A module whose directory does not exist is left out.
     */
    public static List<Path> declared(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        for (Path module : modules(dir, false)) {
            out.add(module);
            out.addAll(declared(module));
        }
        return out;
    }

    /**
     * The module directories the POM in {@code dir} declares <b>inside its profiles</b>, any profile, not
     * transitively. Empty when the POM has no profile that lists modules.
     */
    public static List<Path> declaredInProfiles(Path dir) throws IOException {
        return modules(dir, true);
    }

    private static List<Path> modules(Path dir, boolean inProfiles) throws IOException {
        Path pom = dir.resolve("pom.xml");
        List<Path> out = new ArrayList<>();
        if (!Files.isRegularFile(pom)) {
            return out;
        }
        Element project;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            project = factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        } catch (Exception unreadable) {
            throw new IOException("cannot read the module list from " + pom, unreadable);
        }
        if (inProfiles) {
            for (Element profiles : children(project, "profiles")) {
                for (Element profile : children(profiles, "profile")) {
                    collect(dir, profile, out);
                }
            }
        } else {
            collect(dir, project, out);
        }
        return out;
    }

    private static void collect(Path dir, Element parent, List<Path> out) {
        for (Element modules : children(parent, "modules")) {
            for (Element module : children(modules, "module")) {
                Path path = dir.resolve(module.getTextContent().strip()).normalize();
                if (Files.isDirectory(path) && !out.contains(path)) {
                    out.add(path);
                }
            }
        }
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<>();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && name.equals(element.getNodeName())) {
                out.add(element);
            }
        }
        return out;
    }
}
