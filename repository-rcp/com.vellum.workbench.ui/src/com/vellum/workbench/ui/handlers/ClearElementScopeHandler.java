package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.HistoryBrowserView;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.ui.IWorkbenchPart;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Clears the History Browser's element scope (M7; drill-down {@code vellum-rcp-history-browser.md} §8), restoring the
 * project's full history after a {@link ShowElementHistoryHandler} filter. A no-op when the browser is unscoped.
 */
public final class ClearElementScopeHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) {
        HistoryBrowserView view = historyView(event);
        if (view != null) {
            view.clearScope();
        }
        return null;
    }

    private static HistoryBrowserView historyView(ExecutionEvent event) {
        IWorkbenchPart part = HandlerUtil.getActivePart(event);
        if (part instanceof HistoryBrowserView active) {
            return active;
        }
        var window = HandlerUtil.getActiveWorkbenchWindow(event);
        if (window == null || window.getActivePage() == null) {
            return null;
        }
        return (HistoryBrowserView) window.getActivePage().findView(HistoryBrowserView.ID);
    }
}
