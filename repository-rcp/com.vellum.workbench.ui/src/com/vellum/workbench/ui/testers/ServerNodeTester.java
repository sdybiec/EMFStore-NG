package com.vellum.workbench.ui.testers;

import com.vellum.workbench.ui.session.RepositoryServerNode;
import org.eclipse.core.expressions.PropertyTester;

/**
 * Core-expression property tester on a selected {@link RepositoryServerNode} (P3 saved-servers registry). The single
 * property {@code serverConnected} is true when the selected server root currently has a live session — so the popup
 * shows <b>Disconnect Server</b> on a connected root and <b>Connect</b> on a saved-but-disconnected one. Registered on
 * {@code Object} so a non-server selection simply tests false.
 */
public final class ServerNodeTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        if (!"serverConnected".equals(property) || !(receiver instanceof RepositoryServerNode node)) {
            return false;
        }
        boolean expected = !(expectedValue instanceof Boolean b) || b;
        return node.connected() == expected;
    }
}
