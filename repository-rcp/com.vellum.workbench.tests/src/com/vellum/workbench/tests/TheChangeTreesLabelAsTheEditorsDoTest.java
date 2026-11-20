package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import com.humanfactor.emf.repository.clientkit.emf.ItemProviderLabeller;
import com.humanfactor.emf.repository.clientkit.samples.SampleLibrary;
import com.humanfactor.emf.repository.clientkit.sync.ElementLabellers;
import com.humanfactor.emf.repository.clientkit.sync.NameResolver;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import com.vellum.rcp.ui.changetree.ChangeTree;
import com.vellum.rcp.ui.changetree.ChangeTreeSettings;
import com.vellum.rcp.ui.changetree.ElementTypeIcons;
import com.vellum.workbench.emf.WorkbenchMetamodels;
import java.util.List;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.junit.Test;

/**
 * <b>The workbench's change trees name elements and features as its editors do.</b>
 *
 * <p>The Commit dialog read "Set author in Book b0 to Writer w0" for the Gutenberg library: a Book has a title and a
 * Writer a first name, and the trees named elements by a {@code name} attribute. The workbench now installs an
 * {@link ItemProviderLabeller} at start-up, over the same item providers as its reflective editor. The labelling itself
 * is {@code ItemProviderLabellerTest}'s, in the kit's EMF layer; this is the wiring: that start-up installs it, that it
 * sees the workbench's registered metamodels, and that the tree can turn the element's image into an icon.
 */
public final class TheChangeTreesLabelAsTheEditorsDoTest {

    /** Start-up extensions run after the workbench opens; how long the labeller gets to appear. */
    private static final long STARTUP_MILLIS = 30_000;

    @Test
    public void startUpInstallsItemProviderLabelsForTheSampleLibrary() throws InterruptedException {
        long deadline = System.currentTimeMillis() + STARTUP_MILLIS;
        while (!(ElementLabellers.current() instanceof ItemProviderLabeller)
                || !WorkbenchMetamodels.registry().isRegistered(SampleLibrary.LIBRARY_NS)) {
            assertTrue("MetamodelStartup never installed the item-provider labeller, or never registered the sample",
                    System.currentTimeMillis() < deadline);
            Thread.sleep(100);
        }
        InMemoryModelElement book = new InMemoryModelElement(ModelElementId.fromString("b0"), "Book");
        book.setAttribute("title", "A Study of Fairy Tales");
        InMemoryProject project = new InMemoryProject();
        project.addElement(book);
        NameResolver names = NameResolver.forProject(project);

        assertEquals("Book A Study of Fairy Tales", names.nameOf(book.id()));
        assertEquals("Borrowed Books", names.featureName("Library", "borrowedBooks"));
        Object image = names.imageOf(book.id());
        assertNotNull("the book's item provider gave no image", image);
        assertNotNull("the tree cannot turn the book's image into an icon", ElementTypeIcons.imageFor(image));

        InMemoryModelElement stranger = new InMemoryModelElement(ModelElementId.fromString("x0"), "NoSuchClass");
        project.addElement(stranger);
        String[] rows = new String[2];
        Image[] icons = new Image[2];
        Display.getDefault().syncExec(() -> {
            Shell shell = new Shell(Display.getDefault());
            try {
                Composite tree = ChangeTree.create(shell, List.of(
                        new AttributeOperation(book.id(), "pages", null, 7),
                        new AttributeOperation(stranger.id(), "pages", null, 7)), names, withIcons());
                Tree widget = find(tree);
                for (int i = 0; i < 2; i++) {
                    TreeItem element = widget.getItem(i).getItem(0); // an operation's first child: the element
                    rows[i] = element.getText();
                    icons[i] = element.getImage();
                }
            } finally {
                shell.dispose();
            }
        });
        assertEquals("the tree's element row", "Book A Study of Fairy Tales", rows[0]);
        assertNotNull(icons[0]);
        assertNotSame("the book's row shows the generic element icon, not its own", icons[1], icons[0]);
    }

    private static Tree find(Control control) {
        if (control instanceof Tree tree) {
            return tree;
        }
        if (control instanceof Composite composite) {
            for (Control child : composite.getChildren()) {
                Tree found = find(child);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** The workbench's own default; ChangeTreeSettings.defaults() has type icons off. */
    private static ChangeTreeSettings withIcons() {
        return new ChangeTreeSettings() {
            @Override public String nameDisplay() {
                return NAME_DISPLAY_NAME;
            }

            @Override public boolean showTypeIcons() {
                return true;
            }

            @Override public int autoExpandLimit() {
                return 20;
            }

            @Override public String lastFilter() {
                return "";
            }

            @Override public void rememberFilter(String text) {
            }
        };
    }
}
