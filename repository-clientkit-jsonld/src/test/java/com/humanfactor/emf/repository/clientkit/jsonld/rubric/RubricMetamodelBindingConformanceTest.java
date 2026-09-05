package com.humanfactor.emf.repository.clientkit.jsonld.rubric;

import static java.nio.charset.StandardCharsets.UTF_8;

import com.humanfactor.emf.repository.clientkit.jsonld.JsonLdDocument;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;
import com.humanfactor.emf.repository.clientkit.testkit.MetamodelBindingContract;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElement;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.model.Project;

import java.util.List;

/**
 * The Rubric family satisfies the shared {@link MetamodelBindingContract}.
 *
 * <p>It is the only shipped family that contributes a {@code validator()}, so it is the one that must supply a
 * {@link #conformingProject()} — the contract asserts that rather than skipping, because a family able to satisfy a
 * validator case by supplying nothing is the shape the contract exists to rule out.
 */
class RubricMetamodelBindingConformanceTest extends MetamodelBindingContract<JsonLdDocument> {

    private static final String MM_ID = "https://example.org/metamodels/conformance/1";

    private static final byte[] SOURCE = ("""
            { "$grammar": "vellum/rubric/1", "id": "%s",
              "classes": {
                "Book": { "features": {
                  "title": { "attr": "string", "required": true },
                  "isbn":  { "attr": "string" } } } } }""".formatted(MM_ID)).getBytes(UTF_8);

    private final RubricMetamodelBinding binding =
            new RubricMetamodelBinding(RubricParser.parse(new String(SOURCE, UTF_8)), SOURCE);

    @Override
    protected MetamodelBinding<JsonLdDocument> binding() {
        return binding;
    }

    @Override
    protected JsonLdDocument model() {
        return new JsonLdDocument(MM_ID, List.of());
    }

    @Override
    protected MetamodelBindingProvider provider() {
        return new RubricMetamodelBindingProvider();
    }

    @Override
    protected Project conformingProject() {
        InMemoryProject project = new InMemoryProject();
        ModelElement book = ModelElement.create(ModelElementId.fromString("b1"), "Book");
        book.setAttribute("title", "Engines");
        project.addElement(book);
        return project;
    }
}
