package com.humanfactor.emf.repository.clientkit.emf;

import com.humanfactor.emf.repository.client.ChangeRecorder;
import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.testkit.EditedModelReachesTheSpaceContract;
import com.humanfactor.emf.repository.model.Project;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.emf.common.command.BasicCommandStack;
import org.eclipse.emf.common.command.CommandStack;
import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;
import org.eclipse.emf.edit.command.MoveCommand;
import org.eclipse.emf.edit.command.SetCommand;
import org.eclipse.emf.edit.domain.AdapterFactoryEditingDomain;
import org.eclipse.emf.edit.provider.ReflectiveItemProviderAdapterFactory;
import org.junit.jupiter.api.Nested;

/**
 * <b>All three recorders keep their space holding what the model shows, over a copy and over a write-through
 * {@link EmfProject}</b>: {@link EditedModelReachesTheSpaceContract}, six ways.
 *
 * <p>The two halves fail differently and both matter. Over a <b>copy</b>, a recorder that only records leaves the
 * space at its old content: the reported defect. Over a <b>write-through</b> model, a recorder that also applies
 * applies every edit twice, because the model already is the project. Each recorder decides which it has from the
 * space ({@link NotificationChangeRecorder#recordsOverACopy}); nothing configures it, so each half is run against the
 * same construction a caller writes.
 *
 * <p>The notification recorder has no undo of its own. Its runs use a plain EMF command stack, whose undo fires the
 * inverse notifications, which it records as new edits: how an editor without a {@link CommandStackChangeRecorder}
 * undoes.
 */
class RecordersKeepTheirSpaceTest {

    @Nested
    class TheCommandRecorderOverACopy extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.overACopy(Recording.COMMANDS);
        }
    }

    @Nested
    class TheCommandRecorderWritingThrough extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.writingThrough(Recording.COMMANDS);
        }
    }

    @Nested
    class TheNotificationRecorderOverACopy extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.overACopy(Recording.NOTIFICATIONS);
        }
    }

    @Nested
    class TheNotificationRecorderWritingThrough extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.writingThrough(Recording.NOTIFICATIONS);
        }
    }

    @Nested
    class TheTransactionalRecorderOverACopy extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.overACopy(Recording.TRANSACTIONS);
        }
    }

    @Nested
    class TheTransactionalRecorderWritingThrough extends EditedModelReachesTheSpaceContract {
        @Override
        protected Editing open() {
            return Fixture.writingThrough(Recording.TRANSACTIONS);
        }
    }

    /**
     * Which recorder, and the stack that goes with it. The command recorder pops by command and needs the Vellum
     * stack; the notification recorder sees only notifications, so a plain EMF stack is the honest one. The
     * transactional recorder is driven as an EMF Transaction domain drives it: once per committed transaction, with
     * that transaction's notifications. Here a transaction is one command, its undo or its redo.
     */
    private enum Recording { COMMANDS, NOTIFICATIONS, TRANSACTIONS }

    /** A library of four writers, a plain containment list as the Gutenberg metamodel's is, plus an attribute. */
    private static final class Fixture implements EditedModelReachesTheSpaceContract.Editing {

        private static final EmfModelMapper MAPPER = new EmfModelMapper();
        private static final EPackage PKG;
        private static final EReference WRITERS;
        private static final EAttribute NAME;

        static {
            EcoreFactory f = EcoreFactory.eINSTANCE;
            PKG = f.createEPackage();
            PKG.setName("keep");
            PKG.setNsURI("http://example.org/recorders-keep-their-space");
            PKG.setNsPrefix("keep");
            EClass writer = f.createEClass();
            writer.setName("Writer");
            NAME = f.createEAttribute();
            NAME.setName("name");
            NAME.setEType(EcorePackage.Literals.ESTRING);
            writer.getEStructuralFeatures().add(NAME);
            EClass library = f.createEClass();
            library.setName("Library");
            WRITERS = f.createEReference();
            WRITERS.setName("writers");
            WRITERS.setEType(writer);
            WRITERS.setContainment(true);
            WRITERS.setUpperBound(-1);
            library.getEStructuralFeatures().add(WRITERS);
            PKG.getEClassifiers().add(writer);
            PKG.getEClassifiers().add(library);
        }

        private final ProjectSpace space;
        private final XMIResource model;
        private final CommandStack stack;
        private final AdapterFactoryEditingDomain domain;
        private final ChangeRecorder recorder;
        /** The notifications of the transaction in progress, for {@link Recording#TRANSACTIONS}; null otherwise. */
        private final List<Notification> transaction;

        private Fixture(ProjectSpace space, XMIResource model, Recording recording) {
            this.space = space;
            this.model = model;
            if (recording == Recording.COMMANDS) {
                VellumCommandStack commands = new VellumCommandStack();
                this.stack = commands;
                this.recorder = new CommandStackChangeRecorder(model, commands);
                this.transaction = null;
            } else if (recording == Recording.NOTIFICATIONS) {
                this.stack = new BasicCommandStack();
                this.recorder = new NotificationChangeRecorder(model);
                this.transaction = null;
            } else {
                this.stack = new BasicCommandStack();
                this.recorder = new TransactionalChangeRecorder(model);
                this.transaction = new ArrayList<>();
                model.eAdapters().add(new EContentAdapter() {
                    @Override
                    public void notifyChanged(Notification notification) {
                        super.notifyChanged(notification);
                        transaction.add(notification);
                    }
                });
            }
            this.domain = new AdapterFactoryEditingDomain(new ReflectiveItemProviderAdapterFactory(), stack);
            recorder.install(() -> space);
        }

        /** The space holds a project of its own; the model is materialized from it, as an editor does. */
        static Fixture overACopy(Recording recording) {
            ProjectSpace space = new ProjectSpace("p", MAPPER.toProject(seeded()));
            XMIResource copy = MAPPER.toResource(EmfModelMapper.domainOnly(space.project()), PKG,
                    MAPPER.newResourceSet(PKG), URI.createURI("copy.xmi"));
            return new Fixture(space, copy, recording);
        }

        /** The space's project is a write-through {@link EmfProject} over the very model the recorder watches. */
        static Fixture writingThrough(Recording recording) {
            XMIResource model = seeded();
            ProjectSpace space = new ProjectSpace("p", new EmfProject(model, PKG));
            return new Fixture(space, model, recording);
        }

        private static XMIResource seeded() {
            XMIResource resource = (XMIResource) MAPPER.newResourceSet(PKG).createResource(URI.createURI("seed.xmi"));
            EObject library = EcoreUtil.create((EClass) PKG.getEClassifier("Library"));
            resource.setID(library, "lib");
            resource.getContents().add(library);
            for (int i = 1; i <= 4; i++) {
                EObject writer = EcoreUtil.create(WRITERS.getEReferenceType());
                writer.eSet(NAME, "Writer" + i);
                writers(library).add(writer);
                resource.setID(writer, "w" + i);
            }
            return resource;
        }

        @SuppressWarnings("unchecked")
        private static EList<EObject> writers(EObject library) {
            return (EList<EObject>) library.eGet(WRITERS);
        }

        private EObject library() {
            return model.getEObject("lib");
        }

        @Override
        public ProjectSpace space() {
            return space;
        }

        @Override
        public Project shown() {
            return MAPPER.toProject(model);
        }

        @Override
        public Project spaceAsShown() {
            return EmfModelMapper.domainOnly(space.project());
        }

        @Override
        public void edit(int n) {
            List<EObject> writers = writers(library());
            inOneTransaction(() -> stack.execute(n == 0
                    ? MoveCommand.create(domain, library(), WRITERS, writers.get(writers.size() - 1), 0) // a reorder
                    : SetCommand.create(domain, writers.get(1), NAME, "Renamed")));
        }

        @Override
        public void undo() {
            inOneTransaction(stack::undo);
        }

        @Override
        public void redo() {
            inOneTransaction(stack::redo);
        }

        /** Runs {@code change}; for the transactional recorder, then commits its notifications as one transaction. */
        private void inOneTransaction(Runnable change) {
            if (transaction == null) {
                change.run();
                return;
            }
            transaction.clear();
            change.run();
            ((TransactionalChangeRecorder) recorder).recordTransaction(List.copyOf(transaction));
        }

        @Override
        public void close() {
            recorder.uninstall();
        }
    }
}
