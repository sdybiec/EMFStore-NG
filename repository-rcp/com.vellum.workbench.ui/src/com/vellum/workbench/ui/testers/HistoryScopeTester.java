package com.vellum.workbench.ui.testers;

import com.vellum.workbench.ui.HistoryBrowserView;
import org.eclipse.core.expressions.PropertyTester;

/**
 * Core-expression property tester on the active part. The single property {@code historyElementScoped} is true when
 * the active part is the {@link HistoryBrowserView} and it currently has an element scope — so <b>Show All
 * Versions</b> is enabled only when there is a scope to clear, instead of being offered on the full history where it
 * is the no-op {@code ClearElementScopeHandler} already documents.
 *
 * <p>Registered on {@code Object} for the same reason as the siblings in this package: a {@code <test>} whose
 * receiver type has no matching tester throws a {@code CoreException}, and {@code activePart} is whatever part
 * happens to be active. Registering on {@code Object} means a tester is always found; any other part tests false.
 *
 * <p>The property reads state the view owns rather than the workbench's selection, so nothing invalidates it when the
 * scope changes. That is fine <em>here</em> and only here: the command is contributed to a context menu, and Eclipse
 * rebuilds a context menu's contributions on every show, so the expression is evaluated afresh each time. A first cut
 * added an {@code IEvaluationService.requestEvaluation} call in the view for this; falsification showed removing it
 * changed nothing, so it is gone. Give this command a toolbar or main-menu contribution and it will be needed, because
 * those cache their enablement.
 */
public final class HistoryScopeTester extends PropertyTester {

    @Override
    public boolean test(Object receiver, String property, Object[] args, Object expectedValue) {
        if (!"historyElementScoped".equals(property) || !(receiver instanceof HistoryBrowserView view)) {
            return false;
        }
        boolean expected = !(expectedValue instanceof Boolean b) || b;
        return view.isElementScoped() == expected;
    }
}
