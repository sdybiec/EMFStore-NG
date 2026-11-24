import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.eclipse.emf.codegen.ecore.generator.Generator;
import org.eclipse.emf.codegen.ecore.genmodel.GenModel;
import org.eclipse.emf.codegen.ecore.genmodel.GenModelPackage;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenBaseGeneratorAdapter;
import org.eclipse.emf.codegen.ecore.genmodel.generator.GenModelGeneratorAdapterFactory;
import org.eclipse.emf.common.util.BasicMonitor;
import org.eclipse.emf.common.util.Diagnostic;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

/**
 * Generates a genmodel's editor plug-in outside Eclipse with dynamicTemplates on, twice: into an empty directory, and
 * in place over a copy of an existing editor's src. Prints what each run reported and what it wrote.
 *
 * <pre>
 * java -cp &lt;EMF codegen.ecore, codegen, ecore, ecore.xmi, common, and their dependencies&gt; ReproduceEmptyOutput.java \
 *   examples/org.eclipse.emf.examples.library/model/extlibrary.genmodel \
 *   examples/org.eclipse.emf.examples.library.editor/src \
 *   /tmp/repro
 * </pre>
 *
 * Nothing in the generator is configured beyond what a headless build does: the genmodel is loaded, its editor
 * directory is pointed at the output, and its dynamicTemplates attribute is set, as a genmodel kept for the IDE has it.
 */
public class ReproduceEmptyOutput
{
  public static void main(String[] args) throws Exception
  {
    Path genModel = Path.of(args[0]);
    Path editorSource = Path.of(args[1]);
    Path work = Path.of(args[2]);

    Path fresh = work.resolve("fresh");
    String freshDiagnostic = generateEditor(genModel, fresh);
    List<Path> written = files(fresh);
    long empty = written.stream().filter(path -> path.toFile().length() == 0).count();
    System.out.println("Into an empty directory: " + freshDiagnostic + "; " + written.size() + " files written, " + empty + " of them empty");

    Path inPlace = work.resolve("in-place");
    copy(editorSource, inPlace.resolve("src"));
    Path editor = files(inPlace).stream().filter(path -> path.getFileName().toString().equals("EXTLibraryEditor.java")).findFirst().orElseThrow();
    long before = Files.size(editor);
    long generatedBefore = count(editor, "@generated");
    String inPlaceDiagnostic = generateEditor(genModel, inPlace);
    System.out.println("In place: " + inPlaceDiagnostic + "; EXTLibraryEditor.java " + before + " -> " + Files.size(editor) + " bytes, " + generatedBefore + " -> " + count(editor, "@generated") + " @generated tags");
  }

  static String generateEditor(Path genModelPath, Path output) throws IOException
  {
    ResourceSet resourceSet = new ResourceSetImpl();
    resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
    resourceSet.getResourceFactoryRegistry().getExtensionToFactoryMap().put("genmodel", new EcoreResourceFactoryImpl());
    resourceSet.getPackageRegistry().put(EcorePackage.eNS_URI, EcorePackage.eINSTANCE);
    resourceSet.getPackageRegistry().put(GenModelPackage.eNS_URI, GenModelPackage.eINSTANCE);
    resourceSet.getURIConverter().getURIMap().put(URI.createPlatformResourceURI("/out/", false), URI.createFileURI(output.toAbsolutePath() + "/"));

    GenModel genModel = (GenModel)resourceSet.getResource(URI.createFileURI(genModelPath.toAbsolutePath().toString()), true).getContents().get(0);
    genModel.reconcile();
    genModel.setCanGenerate(true);
    genModel.setEditorDirectory("/out/src");
    genModel.setDynamicTemplates(true);

    Generator generator = new Generator();
    generator.getAdapterFactoryDescriptorRegistry().addDescriptor(GenModelPackage.eNS_URI, GenModelGeneratorAdapterFactory.DESCRIPTOR);
    generator.getOptions().resourceSet = resourceSet;
    generator.setInput(genModel);
    Diagnostic diagnostic = generator.generate(genModel, GenBaseGeneratorAdapter.EDITOR_PROJECT_TYPE, new BasicMonitor());
    return "severity " + severity(diagnostic) + (diagnostic.getSeverity() == Diagnostic.OK ? "" : " (" + firstProblem(diagnostic) + ")");
  }

  static String severity(Diagnostic diagnostic)
  {
    switch (diagnostic.getSeverity())
    {
      case Diagnostic.OK: return "OK";
      case Diagnostic.INFO: return "INFO";
      case Diagnostic.WARNING: return "WARNING";
      case Diagnostic.ERROR: return "ERROR";
      default: return String.valueOf(diagnostic.getSeverity());
    }
  }

  static String firstProblem(Diagnostic diagnostic)
  {
    for (Diagnostic child : diagnostic.getChildren())
    {
      if (child.getSeverity() == diagnostic.getSeverity())
      {
        return child.getChildren().isEmpty() ? child.getMessage() : firstProblem(child);
      }
    }
    return diagnostic.getMessage();
  }

  static List<Path> files(Path root) throws IOException
  {
    if (!Files.exists(root))
    {
      return List.of();
    }
    try (Stream<Path> paths = Files.walk(root))
    {
      return paths.filter(Files::isRegularFile).toList();
    }
  }

  static long count(Path file, String needle) throws IOException
  {
    return Files.readString(file).split(java.util.regex.Pattern.quote(needle), -1).length - 1;
  }

  static void copy(Path from, Path to) throws IOException
  {
    try (Stream<Path> paths = Files.walk(from))
    {
      for (Path path : paths.toList())
      {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path))
        {
          Files.createDirectories(target);
        }
        else
        {
          Files.copy(path, target);
        }
      }
    }
  }
}
