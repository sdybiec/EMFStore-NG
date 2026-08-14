package com.vellum.workbench.ui.handlers;

import com.vellum.workbench.ui.preferences.VellumPreferences;
import com.vellum.workbench.ui.services.AutoUpdateService;
import org.eclipse.core.commands.AbstractHandler;
import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.ui.handlers.HandlerUtil;

/**
 * Toggles realtime auto-update (the {@code Vellum ▸ Real-time Updates} checkbox / toolbar button; realtime drill-down).
 * Flips the command's toggle state, switches the {@link AutoUpdateService} on or off to match, and persists the choice
 * to {@link VellumPreferences} so it survives a restart (reconciled at {@code postStartup}).
 */
public final class ToggleRealtimeHandler extends AbstractHandler {

    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        boolean enabled = !HandlerUtil.toggleCommandState(event.getCommand()); // toggleCommandState returns the old value
        AutoUpdateService.get().setEnabled(enabled);
        VellumPreferences.store().setValue(VellumPreferences.REALTIME_ENABLED, enabled);
        return null;
    }
}
