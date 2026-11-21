package com.vellum.codegen;

import org.eclipse.emf.codegen.ecore.generator.GeneratorAdapterFactory;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelPackage;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapterFactory;
import org.eclipse.emf.common.notify.Adapter;

/**
 * EMF's generator adapter factory, with the Vellum editor templates in place of EMF's three. Register it in place of
 * {@link GenModelGeneratorAdapterFactory#DESCRIPTOR} for the GenModel package:
 *
 * <pre>{@code generator.getAdapterFactoryDescriptorRegistry()
 *         .addDescriptor(GenModelPackage.eNS_URI, VellumGeneratorAdapterFactory.DESCRIPTOR);}</pre>
 *
 * Every other template is EMF's own, and with the genmodel switch off so are these three in effect.
 */
public class VellumGeneratorAdapterFactory extends GenModelGeneratorAdapterFactory {

    /** Creates this factory; the registry asks for one per generator. */
    public static final GeneratorAdapterFactory.Descriptor DESCRIPTOR = VellumGeneratorAdapterFactory::new;

    /** The package this factory serves, for the registry. */
    public static final String PACKAGE_NS_URI = GenModelPackage.eNS_URI;

    @Override
    public Adapter createGenModelAdapter() {
        if (genModelGeneratorAdapter == null) {
            genModelGeneratorAdapter = new VellumGenModelGeneratorAdapter(this);
        }
        return genModelGeneratorAdapter;
    }

    @Override
    public Adapter createGenPackageAdapter() {
        if (genPackageGeneratorAdapter == null) {
            genPackageGeneratorAdapter = new VellumGenPackageGeneratorAdapter(this);
        }
        return genPackageGeneratorAdapter;
    }
}
