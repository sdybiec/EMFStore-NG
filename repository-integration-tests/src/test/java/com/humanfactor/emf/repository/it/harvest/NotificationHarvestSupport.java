package com.humanfactor.emf.repository.it.harvest;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.clientkit.emf.EmfModelMapper;
import com.humanfactor.emf.repository.clientkit.emf.NotificationChangeRecorder;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AbstractOperation;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.ResourceSet;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.emf.ecore.xmi.XMIResource;

import java.nio.file.Path;
import java.util.List;

/**
 * Substrate for the Tier-3 notification-recording harvest: a live {@link XMIResource} over the reserved
 * topology metamodel ({@code topology.ecore} — a {@code Node} whose references span a plain 1:1, a 1:1 / 1:N
 * / N:M opposite pair, and containment), with a {@link NotificationChangeRecorder} installed. Edit an EMF
 * object and read back the operations the recorder translated the notifications into — the Vellum analog of
 * EMFStore's {@code changetracking.test} bundle.
 */
final class NotificationHarvestSupport {

    private final EClass nodeClass;
    final XMIResource resource;
    final ProjectSpace ps;

    NotificationHarvestSupport() throws Exception {
        EmfModelMapper mapper = new EmfModelMapper();
        ResourceSet rs = mapper.newResourceSet();
        nodeClass = (EClass) mapper.loadMetamodel(rs, ecore()).get(0).getEClassifier("Node");
        resource = (XMIResource) rs.createResource(URI.createURI("topology-live.xmi"));
        ps = new ProjectSpace("p", new InMemoryProject());
        new NotificationChangeRecorder(resource).install(ps);
    }

    /** A new root {@code Node} with a fixed XMI id (set before attach, so the recorder uses it). */
    EObject node(String id) {
        EObject n = EcoreUtil.create(nodeClass);
        resource.setID(n, id);          // fix the id the recorder will report, before the create notification
        resource.getContents().add(n);
        return n;
    }

    EStructuralFeature f(String name) {
        return nodeClass.getEStructuralFeature(name);
    }

    /** Clears the pending list so the next edit's operations are read in isolation. */
    void reset() {
        ps.clearPending();
    }

    List<AbstractOperation> recorded() {
        return ps.pendingOperations();
    }

    static ModelElementId id(String value) {
        return ModelElementId.fromString(value);
    }

    private static URI ecore() throws Exception {
        return URI.createFileURI(Path.of(NotificationHarvestSupport.class.getResource("/models/topology.ecore")
                .toURI()).toAbsolutePath().toString());
    }
}
