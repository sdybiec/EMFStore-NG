package com.vellum.workbench.tests;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.waits.DefaultCondition;
import org.junit.Assume;

/**
 * Native input that is only delivered once SWT confirms it will reach the control the test means.
 *
 * <h2>Why a test needs this at all</h2>
 * {@link Display#post} hands an event to the operating system, and the operating system delivers it wherever it
 * goes: a click to whatever is under the pointer, a key to whatever has keyboard focus. On a CI display nothing
 * else is open, so that is always the workbench. On a developer's Windows desktop it is not. Windows does not let
 * a background process take the foreground, so {@code Shell.forceActive()} can fail silently, and a native click
 * or key then lands in the developer's own editor or terminal. The test meanwhile times out with a message about
 * the workbench.
 *
 * <p>So each gesture is preceded by the question SWT can answer. For a click, after the pointer moves: is the
 * target the control under it ({@link Display#getCursorControl})? For a key: does the target have keyboard focus
 * ({@link Display#getFocusControl})? If not, the test fails, says what is in the way, and presses nothing. A
 * failure here therefore means the input had nowhere safe to go, not that the workbench mishandled it.
 *
 * <p>This was written after {@code NativeClicksInTheModelExplorerBindTheHistoryBrowserTest} failed on Windows by
 * clicking a row that had been scrolled out of view. That cause was a missing scroll, but the same failure would
 * have come from a window in front, and nothing in the test could tell the two apart. Both checks were confirmed
 * to pass under GTK and Xvfb; neither has yet run on Windows.
 *
 * <p>A display that refuses to post at all still <em>skips</em>, as each test did before: that is a probe of the
 * machine, not a judgement about the code.
 */
final class NativeInput {

    /** How long to wait for a posted pointer move to be reflected, or for focus to settle. */
    private static final long SETTLE_MILLIS = 5_000;

    private NativeInput() {
    }

    /**
     * A left click at {@code at}, in display coordinates, which must land on {@code target}.
     *
     * @param what names the target in a failure, as a reader would: "the Cancel button", not a widget class
     */
    static void click(Control target, Point at, String what) {
        boolean moved = WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                post(target.getDisplay(), SWT.MouseMove, at.x, at.y, 0));
        Assume.assumeTrue("the display refused to post a native mouse move — on X11, no XTest on this server",
                moved);

        WorkbenchBotTest.bot.waitUntil(until(
                () -> WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                        target.getDisplay().getCursorControl() == target),
                () -> WorkbenchBotTest.onUiThread((Result<String>) () -> {
                    Control under = target.getDisplay().getCursorControl();
                    if (under == null) {
                        return "no control of this workbench is under the pointer at " + at + ", where " + what
                                + " should be: another application's window, or the bare desktop, is there, and "
                                + "a click would go to it. " + FOREGROUND_ADVICE + " Nothing was pressed.";
                    }
                    return "the pointer at " + at + " is over " + describe(under) + ", not " + what + " ("
                            + describe(target) + "), so the target is covered or out of view and a click would "
                            + "land on the wrong control. Nothing was pressed.";
                })), SETTLE_MILLIS);

        boolean pressed = WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                post(target.getDisplay(), SWT.MouseDown, at.x, at.y, 1)
                        && post(target.getDisplay(), SWT.MouseUp, at.x, at.y, 1));
        Assume.assumeTrue("the display refused to post a native mouse click — on X11, no XTest on this server",
                pressed);
    }

    /**
     * A key press and release, which must go to {@code focus}.
     *
     * @param character the character the key types, or {@code 0} for a key that types none (an arrow)
     * @param what      names the control in a failure, as a reader would
     */
    static void key(Control focus, int keyCode, char character, String what) {
        WorkbenchBotTest.bot.waitUntil(until(
                () -> WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                        focus.getDisplay().getFocusControl() == focus),
                () -> WorkbenchBotTest.onUiThread((Result<String>) () -> {
                    Control focused = focus.getDisplay().getFocusControl();
                    if (focused == null) {
                        return "this workbench does not have keyboard focus, so another application's window "
                                + "does and the key would be typed into it, not into " + what + ". "
                                + FOREGROUND_ADVICE + " Nothing was pressed.";
                    }
                    return "keyboard focus is on " + describe(focused) + ", not " + what + " (" + describe(focus)
                            + "), so the key would go there. Nothing was pressed.";
                })), SETTLE_MILLIS);

        boolean pressed = WorkbenchBotTest.onUiThread((Result<Boolean>) () -> {
            Event down = new Event();
            down.type = SWT.KeyDown;
            down.keyCode = keyCode;
            down.character = character;
            Event up = new Event();
            up.type = SWT.KeyUp;
            up.keyCode = keyCode;
            up.character = character;
            return focus.getDisplay().post(down) && focus.getDisplay().post(up);
        });
        Assume.assumeTrue("the display refused to post a native key event — on X11, no XTest on this server",
                pressed);
    }

    private static final String FOREGROUND_ADVICE = "On Windows, keep the workbench in front while the UI tests "
            + "run: Windows does not let a background process take the foreground, so forceActive() cannot fix "
            + "this from inside the test.";

    /** A control as a reader can find it: its own description, and the title of the window it is in. */
    private static String describe(Control control) {
        return control + " in the window '" + control.getShell().getText() + "'";
    }

    private static boolean post(Display display, int type, int x, int y, int button) {
        Event event = new Event();
        event.type = type;
        event.x = x;
        event.y = y;
        if (button != 0) {
            event.button = button;
        }
        return display.post(event);
    }

    private static DefaultCondition until(BooleanSupplier test, Supplier<String> failure) {
        return new DefaultCondition() {
            @Override
            public boolean test() {
                return test.getAsBoolean();
            }

            @Override
            public String getFailureMessage() {
                return failure.get();
            }
        };
    }
}
