package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link ContentTypeIdentifiers} gives a package that needs a content type an identifier, and changes nothing else in
 * the file. The fixture is the sample genmodel with its identifier removed, which is also a genmodel whose attributes
 * are not in the order EMF writes them: a load-and-save would reorder its {@code dynamicTemplates} and
 * {@code templateDirectory}, and this must not.
 */
class ContentTypeIdentifiersTest {

    private static final String SAMPLE_ID = "contentTypeIdentifier=\"extendedLibrary\"";
    private static final String GIVEN_ID = "contentTypeIdentifier=\"org.eclipse.emf.examples.extlibrary\"";

    @Test
    void theIdentifierIsInsertedWhereEmfWritesItAndNothingElseChanges(@TempDir Path work) throws IOException {
        Path genmodel = AGenmodelWithoutAContentTypeIsRefusedTest.withoutTheContentType(work);

        Map<String, String> given = ContentTypeIdentifiers.write(genmodel);

        assertEquals(Map.of("extlibrary", "org.eclipse.emf.examples.extlibrary"), given);
        String original = Files.readString(EditorGeneration.GENMODEL, StandardCharsets.UTF_8);
        assertEquals(original.replace(SAMPLE_ID, GIVEN_ID), Files.readString(genmodel, StandardCharsets.UTF_8),
                "the file differs from the sample by more than the identifier's value");
        assertEquals(List.of(), ContentTypeRequirement.missing(ContentTypeIdentifiers.load(genmodel)));
    }

    /** A genmodel that needs nothing is not written at all, so its timestamp and bytes are what they were. */
    @Test
    void aGenmodelThatNeedsNothingIsLeftUntouched(@TempDir Path work) throws IOException {
        Path genmodel = AGenmodelWithoutAContentTypeIsRefusedTest.withoutTheContentType(work);
        ContentTypeIdentifiers.write(genmodel);
        String before = Files.readString(genmodel, StandardCharsets.UTF_8);
        long modified = Files.getLastModifiedTime(genmodel).toMillis();

        assertEquals(Map.of(), ContentTypeIdentifiers.write(genmodel));

        assertEquals(before, Files.readString(genmodel, StandardCharsets.UTF_8));
        assertEquals(modified, Files.getLastModifiedTime(genmodel).toMillis());
    }

    @Test
    void aDryRunSaysWhatItWouldGiveAndWritesNothing(@TempDir Path work) throws IOException {
        Path genmodel = AGenmodelWithoutAContentTypeIsRefusedTest.withoutTheContentType(work);
        String before = Files.readString(genmodel, StandardCharsets.UTF_8);

        assertEquals(Map.of("extlibrary", "org.eclipse.emf.examples.extlibrary"),
                ContentTypeIdentifiers.proposed(genmodel));
        assertEquals(before, Files.readString(genmodel, StandardCharsets.UTF_8));
    }

    /** A file whose package tags cannot be matched to its packages is refused rather than guessed at. */
    @Test
    void tagsThatDoNotLineUpAreRefusedAndTheFileIsLeftAlone(@TempDir Path work) throws IOException {
        Path genmodel = AGenmodelWithoutAContentTypeIsRefusedTest.withoutTheContentType(work);
        String text = Files.readString(genmodel, StandardCharsets.UTF_8);
        String withStrayTag = text.replace("<genPackages ", "<!-- <genPackages stray=\"\"> --><genPackages ");
        Files.writeString(genmodel, withStrayTag, StandardCharsets.UTF_8);

        assertThrows(IllegalStateException.class, () -> ContentTypeIdentifiers.write(genmodel));
        assertEquals(withStrayTag, Files.readString(genmodel, StandardCharsets.UTF_8));
    }
}
