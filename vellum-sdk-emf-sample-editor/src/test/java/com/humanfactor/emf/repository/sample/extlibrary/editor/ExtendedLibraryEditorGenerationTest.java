/**
 * Copyright (c) 2026 The Vellum SDK authors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package com.humanfactor.emf.repository.sample.extlibrary.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

/**
 * Verifies that emf-codegen-maven-plugin emitted the EDITOR tier (the {@code ...extlibrary.presentation} package) from
 * extlibrary.genmodel during {@code generate-sources}. This module is generate-only — the Editor tier extends the
 * Eclipse UI/workbench stack and compiles only inside an Eclipse/OSGi runtime (the Tycho bundle
 * {@code repository-rcp/org.eclipse.emf.examples.library.editor}) — so this test reads the generated <em>source text</em>
 * rather than instantiating anything. It closes the three-tier proof: Model, Edit, and now Editor all generate from one
 * {@code .genmodel} in a plain-Maven, JDK-only build.
 */
class ExtendedLibraryEditorGenerationTest {

	/** The four presentation types EMF generates for this metamodel's EDITOR tier. */
	private static final Set<String> EXPECTED_TYPES = Set.of(
			"EXTLibraryEditor",
			"EXTLibraryActionBarContributor",
			"EXTLibraryModelWizard",
			"EXTLibraryEditorPlugin");

	/** Where projectTypes=EDITOR writes, relative to the module (surefire runs with the module as its working dir). */
	private static final Path GENERATED_PRESENTATION =
			Path.of("target/generated-sources/emf-editor/org/eclipse/emf/examples/extlibrary/presentation");

	@Test
	void generatesTheFullPresentationPackage() {
		assertTrue(Files.isDirectory(GENERATED_PRESENTATION),
				"generate-sources should have written the presentation package to " + GENERATED_PRESENTATION.toAbsolutePath());

		Set<String> generatedTypes = javaTypeNamesIn(GENERATED_PRESENTATION);
		assertEquals(new TreeSet<>(EXPECTED_TYPES), new TreeSet<>(generatedTypes),
				"the EDITOR tier should generate exactly the four presentation types");
	}

	@Test
	void eachGeneratedSourceIsRealGeneratorOutput() {
		for (String type : EXPECTED_TYPES) {
			Path source = GENERATED_PRESENTATION.resolve(type + ".java");
			assertTrue(Files.isRegularFile(source), "missing generated source: " + source);
			String body = read(source);
			assertTrue(body.contains("class " + type),
					type + ".java should declare the " + type + " type");
			assertTrue(body.contains("@generated"),
					type + ".java should carry EMF's @generated marker (proving it is generator output)");
		}
	}

	@Test
	void generatesTheEditorRuntimeResources() {
		// plugin.properties (the editor's _UI_* strings) and the model-wizard icons are emitted alongside the sources.
		Path root = Path.of("target/generated-sources/emf-editor");
		assertTrue(Files.isRegularFile(root.resolve("plugin.properties")),
				"the EDITOR tier should generate plugin.properties");
		assertTrue(Files.isRegularFile(root.resolve("icons/full/wizban/NewEXTLibrary.gif")),
				"the EDITOR tier should generate the new-model wizard banner icon");
	}

	@Test
	void generatedTypesMatchTheRcpEditorBundle() {
		// Fidelity check: the same four presentation types the Tycho RCP bundle ships (its compile+run home). Skipped
		// gracefully if the sibling bundle is not on disk (e.g. a partial checkout), so the core generation asserts above
		// remain the source of truth.
		Path rcpPresentation = Path.of(
				"../repository-rcp/org.eclipse.emf.examples.library.editor/src/org/eclipse/emf/examples/extlibrary/presentation");
		Assumptions.assumeTrue(Files.isDirectory(rcpPresentation),
				"RCP editor bundle not present; skipping fidelity comparison");

		Set<String> inBundle = javaTypeNamesIn(rcpPresentation);
		// Both sides of the comparison below are discovered by the SAME predicate, so a predicate that stops
		// matching empties both and the equality passes on nothing. Proven: narrowing javaTypeNamesIn's ".java"
		// suffix left this test GREEN — only its sibling, which compares the generated set against the four names
		// written down in EXPECTED_TYPES, caught it. Pinning the bundle side to that same written-down set makes
		// this comparison independently derived rather than self-referential.
		assertEquals(new TreeSet<>(EXPECTED_TYPES), new TreeSet<>(inBundle),
				"the RCP bundle's presentation package should hold exactly the four types this tier generates; "
						+ "an empty or unexpected reading here means the discovery, not the bundle, has changed");
		assertEquals(new TreeSet<>(inBundle), new TreeSet<>(javaTypeNamesIn(GENERATED_PRESENTATION)),
				"the generated EDITOR tier should match the RCP bundle's presentation types");
	}

	private static Set<String> javaTypeNamesIn(Path dir) {
		try (Stream<Path> files = Files.list(dir)) {
			return files
					.map(p -> p.getFileName().toString())
					.filter(n -> n.endsWith(".java"))
					.map(n -> n.substring(0, n.length() - ".java".length()))
					.collect(Collectors.toCollection(TreeSet::new));
		} catch (IOException e) {
			throw new UncheckedIOException("cannot list " + dir, e);
		}
	}

	private static String read(Path source) {
		try {
			List<String> lines = Files.readAllLines(source);
			return String.join("\n", lines);
		} catch (IOException e) {
			throw new UncheckedIOException("cannot read " + source, e);
		}
	}
}
