package com.humanfactor.emf.repository.clientkit.emf;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.eclipse.emf.common.util.URI;
import org.junit.jupiter.api.Test;

/** {@link VellumUris} recognises the scheme a generated editor's Vellum model is opened on, and nothing else. */
class VellumUrisTest {

    @Test
    void aVellumUriIsOneAndOthersAreNot() {
        assertTrue(VellumUris.isVellum(URI.createURI("vellum:cHJvamVjdA/bW9kZWw/bnM")));
        assertFalse(VellumUris.isVellum(URI.createPlatformResourceURI("/p/library.xmi", true)));
        assertFalse(VellumUris.isVellum(URI.createFileURI("/tmp/library.xmi")));
        assertFalse(VellumUris.isVellum(null));
    }
}
