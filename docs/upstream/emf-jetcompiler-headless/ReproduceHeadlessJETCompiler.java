import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.emf.codegen.jet.JETCompiler;
import org.eclipse.emf.codegen.jet.JETException;
import org.eclipse.emf.codegen.jet.JETProblemListener;

/**
 * Compiles three one-line templates with JETCompiler outside Eclipse: one whose jet directive names a valid package
 * and class, one with an invalid package, and one with an invalid class. Prints the generated package and class lines
 * and any problem the compiler recorded, or the exception that stopped it.
 *
 * <pre>
 * java -cp &lt;EMF codegen, common, JDT core, core.resources and their dependencies&gt; ReproduceHeadlessJETCompiler.java /tmp/repro
 * </pre>
 *
 * The template is named by its absolute file: URI, as a tool that compiles templates from a directory does.
 */
public class ReproduceHeadlessJETCompiler
{
  public static void main(String[] args) throws Exception
  {
    Path work = Files.createDirectories(Path.of(args[0]));
    String[][] cases = { { "com.example.templates", "T" }, { "1bad.pkg", "T" }, { "com.example.templates", "1T" } };
    for (String[] names : cases)
    {
      Path directory = Files.createTempDirectory(work, "jet");
      Path template = directory.resolve("T.javajet");
      Files.writeString(template, "<%@ jet package=\"" + names[0] + "\" class=\"" + names[1] + "\"%>\nhello\n");
      String label = "package=\"" + names[0] + "\" class=\"" + names[1] + "\": ";
      try
      {
        Compiler compiler = new Compiler(template.toUri().toString());
        compiler.parse();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        compiler.generate(out);
        StringBuilder result = new StringBuilder(label);
        out.toString(StandardCharsets.UTF_8).lines().filter(line -> line.startsWith("package ") || line.startsWith("public class ")).forEach(line -> result.append(line.trim()).append(' '));
        for (JETException problem : compiler.problems().getProblems())
        {
          result.append("| recorded: ").append(problem.getMessage());
        }
        System.out.println(result);
      }
      catch (Throwable throwable)
      {
        System.out.println(label + throwable.getClass().getName() + ": " + String.valueOf(throwable.getMessage()).lines().findFirst().orElse(""));
      }
    }
  }

  /** JETCompiler's one-argument constructor, with its problem listener readable. */
  static final class Compiler extends JETCompiler
  {
    Compiler(String templateURI) throws JETException
    {
      super(templateURI);
    }

    JETProblemListener problems()
    {
      return problemListener;
    }
  }
}
