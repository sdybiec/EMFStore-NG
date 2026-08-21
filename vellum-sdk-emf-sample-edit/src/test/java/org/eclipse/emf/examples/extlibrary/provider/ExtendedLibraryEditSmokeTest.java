/**
 * Copyright (c) 2026 The Vellum SDK authors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.examples.extlibrary.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collection;
import java.util.List;

import org.eclipse.emf.edit.provider.IItemLabelProvider;
import org.eclipse.emf.edit.provider.IItemPropertyDescriptor;
import org.eclipse.emf.edit.provider.IItemPropertySource;
import org.eclipse.emf.edit.provider.ITreeItemContentProvider;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Writer;
import org.junit.jupiter.api.Test;

/**
 * Pins the generated EMF.Edit tier (org.eclipse.emf.examples.extlibrary.provider) as a plain-Maven, JDK-only,
 * Eclipse-runtime-free artifact. It proves the three things the EDIT tier exists to provide — labels, tree structure,
 * and property sources — resolve correctly outside OSGi, which in turn proves the committed plugin.properties (under
 * src/main/resources) and the EMFPlugin resource locator are wired onto the classpath at the jar root. It also pins the
 * one {@code @generated NOT} hand edit the tier carries (WriterItemProvider.getText), so a regeneration that failed to
 * preserve it would fail the build.
 */
class ExtendedLibraryEditSmokeTest {

	private final EXTLibraryItemProviderAdapterFactory factory = new EXTLibraryItemProviderAdapterFactory();

	@Test
	void adapterFactoryLabelsAnElementFromPluginProperties() {
		Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
		library.setName("Metropolitan Central Library");

		IItemLabelProvider labels = (IItemLabelProvider) factory.adapt(library, IItemLabelProvider.class);
		assertNotNull(labels, "adapter factory should supply an IItemLabelProvider for Library");

		// getText joins the _UI_Library_type string (resolved from plugin.properties on the classpath) with the name;
		// if the resource locator could not find plugin.properties this would throw MissingResourceException.
		assertEquals("Library Metropolitan Central Library", labels.getText(library));

		// getImage resolves icons/full/obj16/Library.gif through the same resource locator.
		assertNotNull(labels.getImage(library), "adapter factory should supply an icon for Library");
	}

	@Test
	void writerLabelKeepsTheGeneratedNotHandEdit() {
		Writer writer = EXTLibraryFactory.eINSTANCE.createWriter();
		writer.setName("Ada Lovelace");

		IItemLabelProvider labels = (IItemLabelProvider) factory.adapt(writer, IItemLabelProvider.class);
		assertNotNull(labels, "adapter factory should supply an IItemLabelProvider for Writer");

		// WriterItemProvider.getText carries a @generated NOT hand edit: "<name> (<type>)" rather than the stock
		// "<type> <name>". The _UI_Writer_type string still resolves from plugin.properties on the classpath, so this
		// pins both the resource wiring and that the hand edit survives `mvn -Pemf-regen generate-sources`.
		assertEquals("Ada Lovelace (Writer)", labels.getText(writer));
	}

	@Test
	void adapterFactoryExposesContainedChildren() {
		Library library = EXTLibraryFactory.eINSTANCE.createLibrary();
		Writer writer = EXTLibraryFactory.eINSTANCE.createWriter();
		writer.setName("Herbert, Frank");
		Book book = EXTLibraryFactory.eINSTANCE.createBook();
		book.setTitle("Dune");
		book.setAuthor(writer); // exercises the Book.author <-> Writer.books eOpposite from the Model tier
		library.getWriters().add(writer);
		library.getBooks().add(book);

		ITreeItemContentProvider tree = (ITreeItemContentProvider) factory.adapt(library, ITreeItemContentProvider.class);
		assertNotNull(tree, "adapter factory should supply an ITreeItemContentProvider for Library");

		Collection<?> children = tree.getChildren(library);
		assertTrue(children.contains(writer), "Library's children should include its writer");
		assertTrue(children.contains(book), "Library's children should include its book (via the stock containment)");
	}

	@Test
	void adapterFactoryDescribesEditableProperties() {
		Book book = EXTLibraryFactory.eINSTANCE.createBook();
		book.setTitle("Dune");

		IItemPropertySource properties = (IItemPropertySource) factory.adapt(book, IItemPropertySource.class);
		assertNotNull(properties, "adapter factory should supply an IItemPropertySource for Book");

		List<IItemPropertyDescriptor> descriptors = properties.getPropertyDescriptors(book);
		assertTrue(descriptors != null && !descriptors.isEmpty(), "Book should expose property descriptors");
		// The display names come from plugin.properties (_UI_*_feature), again through the resource locator;
		// a missing bundle would surface them as raw keys, so pinning "Title" pins the resource wiring too.
		boolean hasTitle = descriptors.stream().anyMatch(d -> "Title".equals(d.getDisplayName(book)));
		assertTrue(hasTitle, "Book's property descriptors should include a 'Title' feature");
	}
}
