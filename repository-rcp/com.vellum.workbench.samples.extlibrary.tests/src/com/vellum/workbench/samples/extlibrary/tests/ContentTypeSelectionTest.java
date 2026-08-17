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
 * Pins the editor auto-selection for the generated editor shell. A Vellum model has no file on disk, so
 * {@code ModelEditorOpener} detects its content type by feeding a minimal XMI probe (carrying the metamodel
 * namespace) to the platform content-type manager — the generated content type's namespace describer then
 * recognizes it. This test asserts that the same probe resolves to the generated {@code extendedLibrary} content
 * type, which is what makes {@code ModelEditorSelector} pick the generated editor over the reflective fallback.
 *
 * <p>Runs headlessly: the content type comes from the generated model bundle's
 * {@code org.eclipse.core.contenttype.contentTypes} extension, active in the OSGi runtime.
 */
public class ContentTypeSelectionTest {

    /** The generated content type id: the model bundle's id + the local "extendedLibrary" id. */
    private static final String EXTLIBRARY_CONTENT_TYPE = "org.eclipse.emf.examples.library.extendedLibrary";

    @Test
    public void namespaceProbeResolvesToTheGeneratedContentType() throws Exception {
        // Mirrors ModelEditorOpener.namespaceProbe: a minimal XMI doc whose root is in the metamodel namespace.
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<v:Root xmlns:xmi=\"http://www.omg.org/XMI\" xmi:version=\"2.0\" xmlns:v=\""
                + EXTLibraryPackage.eNS_URI + "\"/>";

        // Detection is by content with a null file name (a Vellum model has no file), matching ModelEditorOpener.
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
