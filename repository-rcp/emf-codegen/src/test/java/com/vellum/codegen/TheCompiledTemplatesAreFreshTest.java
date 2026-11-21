package com.vellum.codegen;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.codegen.jet.JETException;
import org.junit.jupiter.api.Test;

/**
 * The committed Java is what the templates compile to now. A template or include edited without recompiling would
 * leave every other test here grading the previous templates.
 */
class TheCompiledTemplatesAreFreshTest {

    @Test
    void eachCompiledTemplateIsWhatItsTemplateCompilesTo() throws IOException, JETException {
        Path module = Path.of("").toAbsolutePath();
        List<String> stale = new ArrayList<>();
        for (String[] template : TemplateCompiler.TEMPLATES) {
            String compiled = TemplateCompiler.compile(module.resolve("templates"), template[0]);
            String committed = Files.readString(TemplateCompiler.source(module, template[1]), StandardCharsets.UTF_8);
            if (!compiled.equals(committed)) {
                stale.add(template[0]);
            }
        }
        assertEquals(List.of(), stale, "templates whose committed Java is stale; recompile them with\n"
                + "  mvn -f repository-rcp/emf-codegen/pom.xml -Pcompile-templates process-classes\n"
                + "and rerun this module's tests, which until then graded the old Java");
    }
}
