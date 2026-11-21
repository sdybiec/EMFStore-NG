package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.emf.codegen.ecore.genmodel.GenDecoration;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The sample genmodel takes neither of the template's other paths, so they are checked here on the same genmodel
 * changed for each: live validation, where EMF generates an anonymous stack subclass that cancels validation before
 * each command, and a switch annotation set to something other than {@code vellum}.
 */
class LiveValidationKeepsItsCancellingStackTest {

    private static final String EDITOR = "src/org/eclipse/emf/examples/extlibrary/presentation/EXTLibraryEditor.java";

    private static void live(GenModel genModel) {
        genModel.setDecoration(GenDecoration.LIVE);
    }

    @Test
    void switchedOffItIsEmfsEditorWithLiveValidation(@TempDir Path emf, @TempDir Path vellum) {
        Map<String, String> expected = EditorGeneration.withEmf(LiveValidationKeepsItsCancellingStackTest::live, emf);
        Map<String, String> actual = EditorGeneration.withVellum(LiveValidationKeepsItsCancellingStackTest::live, vellum);
        assertTrue(expected.get(EDITOR).contains("DiagnosticDecorator.cancel(editingDomain);"),
                "EMF generated no live-validation stack, so the comparison would mean nothing");
        assertEquals(expected, actual);
    }

    @Test
    void switchedOnTheCancellingSubclassExtendsTheVellumStack(@TempDir Path out) {
        String editor = EditorGeneration.withVellum(genModel -> {
            live(genModel);
            EditorGeneration.switchOn(genModel);
        }, out).get(EDITOR);
        String stack = editor.substring(editor.indexOf("BasicCommandStack commandStack ="),
                editor.indexOf("commandStack.addCommandStackListener"));
        assertTrue(stack.contains("new VellumCommandStack()"), stack);
        assertTrue(stack.contains("DiagnosticDecorator.cancel(editingDomain);"), stack);
        assertTrue(stack.contains("super.execute(command);"), stack);
        assertTrue(!stack.contains("new BasicCommandStack"), stack);
    }

    @Test
    void anotherValueOfTheSwitchLeavesItOff(@TempDir Path emf, @TempDir Path vellum) {
        Map<String, String> expected = EditorGeneration.withEmf(emf);
        Map<String, String> actual = EditorGeneration.withVellum(genModel -> EditorGeneration.annotate(genModel, "plain"), vellum);
        List<String> differing = expected.keySet().stream()
                .filter(file -> !expected.get(file).equals(actual.get(file))).toList();
        assertEquals(List.of(), differing);
    }
}
