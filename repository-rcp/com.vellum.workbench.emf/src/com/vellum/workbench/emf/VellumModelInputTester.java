package com.vellum.workbench.emf;

import org.eclipse.core.expressions.PropertyTester;
import org.eclipse.emf.common.ui.URIEditorInput;

/**
 * {@code com.vellum.workbench.emf.isVellumModel}: whether an editor input is a Vellum model opened in a generated EMF
 * editor, which is a {@link URIEditorInput} on a {@code vellum:} URI ({@link VellumModelUri}). The reflective editor's
 * own input is not one; it handles Save As itself.
 */
public final class VellumModelInputTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        return isVellumModel(receiver);
    }

    /** The same test, for code. */
    public static boolean isVellumModel(Object input) {
        return input instanceof URIEditorInput uriInput && uriInput.getURI() != null
                && VellumModelUri.SCHEME.equals(uriInput.getURI().scheme());
    }
}
