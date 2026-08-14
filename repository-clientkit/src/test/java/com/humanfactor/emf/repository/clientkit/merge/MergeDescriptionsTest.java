package com.humanfactor.emf.repository.clientkit.merge;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.humanfactor.emf.repository.client.workspace.ConflictInbox;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.model.InMemoryModelElement;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;
import com.humanfactor.emf.repository.operation.AttributeOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

/** {@link MergeDescriptions} renders a decision's two sides with element names resolved against the project. */
class MergeDescriptionsTest {

    private static ModelElementId id(String v) {
        return ModelElementId.fromString(v);
    }

    @Test
    void resolvesElementNamesInTheYoursVsIncomingRow() {
        InMemoryProject project = new InMemoryProject();
        InMemoryModelElement employee = new InMemoryModelElement(id("e1"), "Employee");
        employee.setAttribute("name", "Jochen Krause");
        project.addElement(employee);

        Decision decision = new Decision(
                List.of(new AttributeOperation(id("e1"), "salary", 100, 200)),  // yours
                List.of(new AttributeOperation(id("e1"), "salary", 100, 300))); // incoming
        ConflictInbox inbox = new ConflictInbox(List.of(decision), List.of());

        String row = MergeDescriptions.forInbox(project, inbox).render(decision);
        assertTrue(row.contains("Set salary in Employee Jochen Krause"), row);
        assertTrue(row.contains("yours") && row.contains("incoming"), row);
    }
}
