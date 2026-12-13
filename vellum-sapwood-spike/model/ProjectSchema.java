import com.humanfactor.emf.repository.emf.EcoreSchemas;
import com.humanfactor.emf.repository.validate.ConformanceSchemaCodec;
import java.util.List;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.EcoreResourceFactoryImpl;

/**
 * Prints the conformance schema Vellum's server derives from an .ecore — the same projection a governed project's
 * server makes on upload — so the spike's in-memory server judges commits by the real rules, not a hand-written copy.
 *
 *   java -cp "$(cat target-classpath.txt)" model/ProjectSchema.java model/plain.ecore > model/plain.schema.json
 */
public class ProjectSchema {
    public static void main(String[] args) throws Exception {
        ResourceSetImpl set = new ResourceSetImpl();
        set.getResourceFactoryRegistry().getExtensionToFactoryMap().put("ecore", new EcoreResourceFactoryImpl());
        Resource r = set.getResource(URI.createFileURI(new java.io.File(args[0]).getAbsolutePath()), true);
        EPackage pkg = (EPackage) r.getContents().get(0);
        System.out.println(ConformanceSchemaCodec.encode(EcoreSchemas.of(pkg.getNsURI(), List.of(pkg))));
    }
}
