package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBinding;
import com.humanfactor.emf.repository.clientkit.mapping.MetamodelBindingProvider;
import com.humanfactor.emf.repository.clientkit.testkit.MetamodelBindingContract;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.ecore.xmi.impl.XMIResourceImpl;

/** The EMF family satisfies the shared {@link MetamodelBindingContract}, as JSON-LD and Rubric do. */
class EmfMetamodelBindingConformanceTest extends MetamodelBindingContract<XMIResource> {

    private static final String NS_URI = "http://example.org/library/conformance";

    private final EmfMetamodelBinding binding = new EmfMetamodelBinding(libraryMetamodel());

    @Override
    protected MetamodelBinding<XMIResource> binding() {
        return binding;
    }

    @Override
    protected XMIResource model() {
        return new XMIResourceImpl();
    }

    @Override
    protected MetamodelBindingProvider provider() {
        return new EmfMetamodelBindingProvider();
    }

    /** library: Book{title:EString, authors:Author[* containment ordered]} · Author{name:EString} */
    private static EPackage libraryMetamodel() {
        EcoreFactory f = EcoreFactory.eINSTANCE;
        EPackage lib = f.createEPackage();
        lib.setName("library");
        lib.setNsURI(NS_URI);
        lib.setNsPrefix("lib");

        EClass author = f.createEClass();
        author.setName("Author");
        EAttribute name = f.createEAttribute();
        name.setName("name");
        name.setEType(EcorePackage.Literals.ESTRING);
        author.getEStructuralFeatures().add(name);

        EClass book = f.createEClass();
        book.setName("Book");
        EAttribute title = f.createEAttribute();
        title.setName("title");
        title.setEType(EcorePackage.Literals.ESTRING);
        book.getEStructuralFeatures().add(title);
        EReference authors = f.createEReference();
        authors.setName("authors");
        authors.setEType(author);
        authors.setContainment(true);
        authors.setUpperBound(-1);
        authors.setOrdered(true);
        book.getEStructuralFeatures().add(authors);

        lib.getEClassifiers().add(book);
        lib.getEClassifiers().add(author);
        return lib;
    }
}
