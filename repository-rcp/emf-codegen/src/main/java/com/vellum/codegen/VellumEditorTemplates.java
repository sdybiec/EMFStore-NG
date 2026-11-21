package com.vellum.codegen;

/**
 * The three EMF templates the Vellum editor templates replace, and the switch that turns their Vellum parts on.
 *
 * <p>Each replacement is a copy of EMF 2.43's template plus include points; the Vellum code is in the include files,
 * and each include file emits nothing unless the genmodel carries {@link #ANNOTATION_SOURCE} with
 * {@code editor=vellum}. So with the switch off these templates generate exactly what EMF's do, which
 * {@code TheSwitchOffGeneratesEmfsEditorTest} checks byte for byte.
 */
public final class VellumEditorTemplates {

    /** The genmodel annotation that turns the Vellum parts on: {@code <genAnnotations source="…"><details key="editor" value="vellum"/>}. */
    public static final String ANNOTATION_SOURCE = "http://humanfactor.com/vellum/codegen";

    /** The detail key, and the value that turns the Vellum editor on. */
    public static final String EDITOR_KEY = "editor";
    public static final String EDITOR_VELLUM = "vellum";

    /** The class each replaced template compiled to. */
    static final String EDITOR = TemplateCompiler.PACKAGE + ".Editor";
    static final String ACTION_BAR_CONTRIBUTOR = TemplateCompiler.PACKAGE + ".ActionBarContributor";
    static final String EDITOR_MANIFEST_MF = TemplateCompiler.PACKAGE + ".ManifestMF";

    private VellumEditorTemplates() {
    }
}
