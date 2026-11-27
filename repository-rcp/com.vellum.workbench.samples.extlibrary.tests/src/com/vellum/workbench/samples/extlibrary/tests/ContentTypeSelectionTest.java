package com.vellum.workbench.samples.extlibrary.tests;

import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.content.IContentType;
import org.eclipse.emf.examples.extlibrary.EXTLibraryPackage;
import org.junit.Test;

/**
 * The generated {@code extendedLibrary} content type is registered and its namespace describer recognizes an XMI
 * document in the sample's namespace: the platform's content-type manager, given a minimal one with no file name,
 * returns it.
 *
 * <p>This no longer pins editor selection, and why is worth keeping. {@code ModelEditorOpener} used to choose from
 * exactly this probe, and this test's {@code contains} was its whole check. But with no file name the platform
 * returns every content type it cannot rule <em>out</em>, so the same probe in an <em>undeclared</em> namespace
 * returned {@code extendedLibrary} too, and a dynamic metamodel's model was routed to the Extended Library editor;
 * {@code contains} could not see that. Selection now reads which content types declare the namespace, and
 * {@code TheEditorChoiceSaysWhyTest}, in the workbench tests, pins both directions.
 *
 * <p>Runs headlessly: the content type comes from the generated model bundle's
 * {@code org.eclipse.core.contenttype.contentTypes} extension, active in the OSGi runtime.
 */
public class ContentTypeSelectionTest {

    /** The generated content type id: the model bundle's id + the local "extendedLibrary" id. */
    private static final String EXTLIBRARY_CONTENT_TYPE = "org.eclipse.emf.examples.library.extendedLibrary";

    @Test
    public void namespaceProbeResolvesToTheGeneratedContentType() throws Exception {
        // A minimal XMI doc whose root is in the metamodel namespace, as ModelEditorOpener's probe used to build.
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<v:Root xmlns:xmi=\"http://www.omg.org/XMI\" xmi:version=\"2.0\" xmlns:v=\""
                + EXTLibraryPackage.eNS_URI + "\"/>";

        // By content with a null file name, since a Vellum model has no file.
        List<String> ids = matchByContent(xml);
        assertTrue("the namespace probe must resolve to the generated content type; got " + ids,
                ids.contains(EXTLIBRARY_CONTENT_TYPE));
    }

    private static List<String> matchByContent(String xml) throws Exception {
        List<String> ids = new ArrayList<>();
        try (InputStream probe = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))) {
            for (IContentType type : Platform.getContentTypeManager().findContentTypesFor(probe, null)) {
                ids.add(type.getId());
            }
        }
        return ids;
    }
}
