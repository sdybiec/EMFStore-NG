package com.vellum.workbench.emf;

import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;

/**
 * Save As, while a generated EMF editor is showing a Vellum model: never enabled.
 *
 * <p><b>What it prevents.</b> A generated editor allows Save As, and its {@code doSaveAs} re-points the editor's first
 * resource at a file and saves it there. On a {@code vellum:} model that resource is the project's live model, so the
 * live model would be renamed to a file: no longer recognisable as Vellum's ({@code VellumModelUri}) while it is
 * still the model every edit is recorded from. The Vellum Workbench registers no Save As action, but the command is
 * defined, handled and enabled all the same, and reachable through Quick Access; measured before this was written.
 *
 * <p><b>Why a handler and not the editor.</b> The editor is generated, and every generated editor allows Save As. A
 * handler active only while a {@code vellum:} input is the active editor's ({@code plugin.xml}, through
 * {@link VellumModelInputTester}) is more specific than the platform's, so it wins exactly there and nowhere else,
 * for every generated editor at once. A Vellum-aware editor template should also answer {@code isSaveAsAllowed()}
 * itself, for hosts without this bundle.
 */
public final class NoSaveAsForVellumModels extends AbstractHandler {

    @Override
    public boolean isEnabled() {
        return false;
    }

    @Override
    public Object execute(ExecutionEvent event) {
        return null; // never enabled, so never run; and if it is, there is nothing that would be correct to do
    }
}
