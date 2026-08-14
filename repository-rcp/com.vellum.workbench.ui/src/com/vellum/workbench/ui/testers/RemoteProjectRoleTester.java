package com.vellum.workbench.ui.testers;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectEntry;
import com.humanfactor.emf.repository.security.Role;
import com.vellum.workbench.ui.actions.RemoteRoles;
import org.eclipse.core.expressions.PropertyTester;

/**
 * Core-expression property tester that gates the Model Repositories commands on the caller's role for the selected
 * remote project (drill-down {@code vellum-rcp-model-repositories.md}). The single property {@code remoteRole} is
 * true when the caller's cached role (see {@link RemoteRoles}) <em>satisfies</em> the role named by the expression's
 * expected value — so {@code value="ADMIN"} gates Delete-on-server on ADMIN, while {@code value="READER"} (satisfied
 * by any listed project) gates read-only actions like Project Properties.
 *
 * <p>Reads only the cache, never the network, so enablement evaluation stays instant; the role is resolved
 * asynchronously by the view and re-evaluation is requested once it lands.
 */
public final class RemoteProjectRoleTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        if (!"remoteRole".equals(property) || !(receiver instanceof RemoteProjectEntry entry)) {
            return false;
        }
        Role required = parseRole(expectedValue);
        if (required == null) {
            return false;
        }
        Role actual = RemoteRoles.of(entry.projectId());
        return actual != null && actual.satisfies(required);
    }

    private static Role parseRole(Object value) {
        if (!(value instanceof String name)) {
            return null;
        }
        try {
            return Role.valueOf(name);
        } catch (IllegalArgumentException notARole) {
            return null;
        }
    }
}
