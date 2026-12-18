package com.vellum.workbench.tests;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.DND;
import org.eclipse.swt.dnd.DropTarget;
import org.eclipse.swt.dnd.DropTargetAdapter;
import org.eclipse.swt.dnd.DropTargetEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swtbot.swt.finder.results.Result;
import org.eclipse.swtbot.swt.finder.results.VoidResult;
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
 * ({@link Display#getFocusControl})? For a drag, at both ends: the click's question before the press, and before
 * the release, does the target's drop target report the drag over it? If not, the test fails, says what is in
 * the way, and presses (or drops) nothing. A failure here therefore means the input had nowhere safe to go, not
 * that the workbench mishandled it.
 *
 * <p>This was written after {@code NativeClicksInTheModelExplorerBindTheHistoryBrowserTest} failed on Windows by
 * clicking a row that had been scrolled out of view. That cause was a missing scroll, but the same failure would
 * have come from a window in front, and nothing in the test could tell the two apart. Both checks were confirmed
 * to pass under GTK and Xvfb. On Windows the click check has since refused a gesture as designed (below).
 *
 * <p>A display that refuses to post at all still <em>skips</em>, as each test did before: that is a probe of the
 * machine, not a judgement about the code.
 *
 * <h2>A sleeping display</h2>
 * The first full Windows run of these tests, left unattended, failed the first native gesture of the run and passed
 * every later one: {@code ADraggedReorder…}, about nineteen minutes into the build, found no control of this
 * workbench under the pointer. Nothing covered the workbench. The screen saver, or the display's power saving, had
 * started while nobody was at the machine; while it runs, Windows reports none of this workbench's windows under
 * the pointer. The gesture's own pointer move ended it, which is why every later gesture passed, but too late for
 * its {@link #SETTLE_MILLIS}. So the first gesture of a run first {@link #wake wakes} the display: it moves the
 * pointer a few pixels back and forth until this workbench is under it or has keyboard focus, for up to
 * {@link #WAKE_MILLIS}, and only then asks its own question. A locked session cannot be woken this way, and the
 * failure says so.
 */
final class NativeInput {

    /** How long to wait for a posted pointer move to be reflected, or for focus to settle. */
    private static final long SETTLE_MILLIS = 5_000;

    /** How long the first gesture of a run waits for a sleeping display to come back. */
    private static final long WAKE_MILLIS = 15_000;

    /** Whether a gesture has already woken the display in this run. Read and written on the test thread only. */
    private static boolean woken;

    private NativeInput() {
    }

    /**
     * A left click at {@code at}, in display coordinates, which must land on {@code target}.
     *
     * @param what names the target in a failure, as a reader would: "the Cancel button", not a widget class
     */
    static void click(Control target, Point at, String what) {
        pointAt(target, at, what);
        boolean pressed = WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                post(target.getDisplay(), SWT.MouseDown, at.x, at.y, 1)
                        && post(target.getDisplay(), SWT.MouseUp, at.x, at.y, 1));
        Assume.assumeTrue("the display refused to post a native mouse click — on X11, no XTest on this server",
                pressed);
    }

    /**
     * A left click at {@code at}, as {@link #click}, pressed only if {@code stillAimed} holds in the same turn of the
     * event loop as the press. A control whose contents can move, such as a tree that a refresh scrolls, can carry
     * what the point was measured on away between measuring and pressing; this refuses to click whatever took its
     * place.
     *
     * @return whether it pressed; false when {@code stillAimed} no longer held, and nothing was pressed
     */
    static boolean clickIfStillAimed(Control target, Point at, String what, BooleanSupplier stillAimed) {
        pointAt(target, at, what);
        Boolean pressed = WorkbenchBotTest.onUiThread((Result<Boolean>) () -> {
            if (!stillAimed.getAsBoolean()) {
                return null;
            }
            return post(target.getDisplay(), SWT.MouseDown, at.x, at.y, 1)
                    && post(target.getDisplay(), SWT.MouseUp, at.x, at.y, 1);
        });
        if (pressed == null) {
            return false;
        }
        Assume.assumeTrue("the display refused to post a native mouse click — on X11, no XTest on this server",
                pressed);
        return true;
    }

    /**
     * Moves the pointer to {@code at} and waits until SWT reports {@code target} under it, pressing nothing. The
     * shared first half of {@link #click} and {@link #drag}; a failure says what is in the way instead.
     */
    private static void pointAt(Control target, Point at, String what) {
        wake(target.getDisplay(), at, () -> target.getDisplay().getCursorControl() != null);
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
                                + "a click would go to it. " + FOREGROUND_ADVICE + " " + ASLEEP_ADVICE
                                + " Nothing was pressed.";
                    }
                    return "the pointer at " + at + " is over " + describe(under) + ", not " + what + " ("
                            + describe(target) + "), so the target is covered or out of view and a click would "
                            + "land on the wrong control. Nothing was pressed.";
                })), SETTLE_MILLIS);
    }

    /**
     * A left-button drag from {@code from} on {@code source} to {@code to} on {@code target}, both in display
     * coordinates, with the pointer checked at <b>both</b> ends.
     *
     * <p>The press is guarded like {@link #click}: nothing is pressed until {@code source} is under the pointer.
     * The release is guarded too, and that is the half a click does not have. A drag that ends over the wrong window
     * drops into it. So if {@code target}'s own SWT drop target has not reported the drag over it when the move
     * finishes, the pointer goes back to {@code from} and the button is released there, which is a drop onto the
     * dragged item itself and a no-op in EMF's drop adapter, and then the test fails. A failure never leaves the
     * button held and never drops anywhere the test did not mean.
     *
     * <p>The release asks the drop target, not {@link Display#getCursorControl}, because mid-drag the second is
     * the wrong question. Under GTK it answered "no control of this workbench" with the drag squarely over the
     * tree: the toolkit holds the pointer grab during a drag and the drag icon sits under the cursor. The drop
     * target's {@code dragEnter}/{@code dragOver}/{@code dragLeave} are the toolkit's own statement of where the
     * drop will go.
     *
     * <p>The move is posted in steps with a pause between them, because a drag is recognised from motion with the
     * button down, beyond a threshold of a few pixels, and a single jump can be read as a click that moved.
     *
     * <h2>Why GTK goes through {@code java.awt.Robot}</h2>
     * On GTK, {@link Display#post} does not inject a mouse button into the X server. It builds a {@code GdkEvent}
     * and queues it in this process ({@code gdk_event_put}), which is enough for a click but leaves the server's
     * button state untouched. Every motion after the press then reports button 1 <em>up</em>, and no drag can
     * ever be recognised. That was measured, not assumed: SWT's own trace of the first attempt read
     * {@code MouseDown}, twelve moves with button 1 up, {@code MouseUp}, and no {@code DragDetect}. A button the
     * server holds needs XTest, which the JDK reaches through {@code Robot}. On Windows {@code post} is
     * {@code SendInput}, which already holds it, so nothing changes there. A machine where {@code Robot} cannot
     * be made (no XTest, or a headless JDK) skips, like a display that refuses {@code post}: a probe of the
     * machine, not a verdict on the code.
     */
    static void drag(Control source, Point from, Control target, Point to, String what) {
        pointAt(source, from, what);
        Display display = source.getDisplay();
        boolean[] over = {false};
        DropTargetAdapter overTarget = new DropTargetAdapter() {
            @Override
            public void dragEnter(DropTargetEvent event) {
                over[0] = true;
            }

            @Override
            public void dragOver(DropTargetEvent event) {
                over[0] = true;
            }

            @Override
            public void dragLeave(DropTargetEvent event) {
                over[0] = false;
            }
        };
        DropTarget dropTarget = WorkbenchBotTest.onUiThread((Result<DropTarget>) () ->
                target.getData(DND.DROP_TARGET_KEY) instanceof DropTarget accepting ? accepting : null);
        if (dropTarget == null) {
            throw new AssertionError("dragging " + what + ": the target accepts no drops at all");
        }
        WorkbenchBotTest.onUiThread((VoidResult) () -> dropTarget.addDropListener(overTarget));
        try {
            Pointer pointer = "gtk".equals(SWT.getPlatform()) ? robot() : posted(display);
            Assume.assumeTrue("the display refused to post a native mouse press — on X11, no XTest on this server",
                    pointer.press(from));
            int steps = 12;
            for (int i = 1; i <= steps; i++) {
                pointer.move(new Point(from.x + (to.x - from.x) * i / steps, from.y + (to.y - from.y) * i / steps));
                WorkbenchBotTest.bot.sleep(40);
            }
            WorkbenchBotTest.bot.sleep(200); // let the drop target compute its feedback for the final position
            // The pointer's control is not named here: mid-drag SWT reports none even over the target (see above).
            String misplaced = over[0] ? null : WorkbenchBotTest.onUiThread((Result<String>) () ->
                    "dragging " + what + ": when the move finished at " + to + ", the drop target of "
                            + describe(target) + " did not report the drag over it, so a release would drop it "
                            + "somewhere else, or nowhere. Either that point is outside the target, or something "
                            + "covers it: on a desktop, most likely another window, and on Windows the workbench "
                            + "cannot bring itself back in front. The button was released back at the start "
                            + "instead, a no-op drop onto the dragged item, so nothing was dropped anywhere else.");
            if (misplaced != null) {
                pointer.move(from);
                WorkbenchBotTest.bot.sleep(200);
                pointer.release(from);
                throw new AssertionError(misplaced);
            }
            pointer.release(to);
        } finally {
            WorkbenchBotTest.onUiThread((VoidResult) () -> dropTarget.removeDropListener(overTarget));
        }
    }

    /** The three things a drag does with the pointer, in display coordinates. */
    private interface Pointer {
        boolean press(Point at);

        void move(Point to);

        void release(Point at);
    }

    /** Through {@link Display#post}: real input on Windows ({@code SendInput}), not on GTK. */
    private static Pointer posted(Display display) {
        return new Pointer() {
            @Override
            public boolean press(Point at) {
                return WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                        post(display, SWT.MouseDown, at.x, at.y, 1));
            }

            @Override
            public void move(Point to) {
                WorkbenchBotTest.onUiThread((Result<Boolean>) () -> post(display, SWT.MouseMove, to.x, to.y, 0));
            }

            @Override
            public void release(Point at) {
                WorkbenchBotTest.onUiThread((Result<Boolean>) () -> post(display, SWT.MouseUp, at.x, at.y, 1));
            }
        };
    }

    /**
     * Through XTest, via {@code java.awt.Robot}, called from the test thread so the UI thread stays free to run
     * the drag. A {@code Robot} that cannot be made answers {@code false} to the press, which skips.
     */
    private static Pointer robot() {
        java.awt.Robot made;
        try {
            made = new java.awt.Robot();
        } catch (java.awt.AWTException | RuntimeException unavailable) { // HeadlessException is a RuntimeException
            made = null;
        }
        java.awt.Robot robot = made;
        int left = java.awt.event.InputEvent.BUTTON1_DOWN_MASK;
        return new Pointer() {
            @Override
            public boolean press(Point at) {
                if (robot == null) {
                    return false;
                }
                robot.mouseMove(at.x, at.y);
                robot.mousePress(left);
                return true;
            }

            @Override
            public void move(Point to) {
                robot.mouseMove(to.x, to.y);
            }

            @Override
            public void release(Point at) {
                robot.mouseMove(at.x, at.y);
                robot.mouseRelease(left);
            }
        };
    }

    /**
     * A key press and release, which must go to {@code focus}.
     *
     * <h2>Why GTK goes through {@code java.awt.Robot} here too</h2>
     * On GTK, {@link Display#post} does not inject a key into the X server either. It builds a {@code GdkEvent} for
     * the first top-level window GDK marks as focused, in the order the root window lists them, and queues it in this
     * process. After a real drag that window is no longer the workbench: GTK's drag leaves one of its hidden 1×1
     * drag windows still marked focused, the key goes to it, and nothing of this workbench ever sees it. That was
     * measured, with the classes in the order GitHub's runner ran them: after {@code ADraggedReorder…}'s drag, Enter
     * posted this way reached no SWT filter at all, while the X server's focus was the workbench, no client held a
     * grab, and the same key sent through XTest by another process arrived. So {@code ANativeEnter…} failed whenever
     * a drag ran before it, and passed alone. XTest sends the key to the window the X server has focused, as a
     * keyboard does, so on GTK the key goes through {@code Robot} like the drag's button. Elsewhere {@code post} is
     * the platform's own input ({@code SendInput} on Windows) and is kept.
     *
     * @param character the character the key types, or {@code 0} for a key that types none (an arrow)
     * @param what      names the control in a failure, as a reader would
     */
    static void key(Control focus, int keyCode, char character, String what) {
        Display display = focus.getDisplay();
        wake(display, WorkbenchBotTest.onUiThread((Result<Point>) display::getCursorLocation),
                () -> display.getFocusControl() != null);
        WorkbenchBotTest.bot.waitUntil(until(
                () -> WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                        focus.getDisplay().getFocusControl() == focus),
                () -> WorkbenchBotTest.onUiThread((Result<String>) () -> {
                    Control focused = focus.getDisplay().getFocusControl();
                    if (focused == null) {
                        return "this workbench does not have keyboard focus, so another application's window "
                                + "does and the key would be typed into it, not into " + what + ". "
                                + FOREGROUND_ADVICE + " " + ASLEEP_ADVICE + " Nothing was pressed.";
                    }
                    return "keyboard focus is on " + describe(focused) + ", not " + what + " (" + describe(focus)
                            + "), so the key would go there. Nothing was pressed.";
                })), SETTLE_MILLIS);

        boolean pressed = "gtk".equals(SWT.getPlatform()) ? robotKey(keyCode) : WorkbenchBotTest.onUiThread((Result<Boolean>) () -> {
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

    /**
     * Presses and releases {@code keyCode} through XTest, from the test thread so the UI thread is free to handle it.
     * Answers {@code false}, which skips, where {@code Robot} cannot be made, as {@link #robot()} does.
     */
    private static boolean robotKey(int keyCode) {
        int awtKey = switch (keyCode) {
            case SWT.CR -> java.awt.event.KeyEvent.VK_ENTER;
            case SWT.ESC -> java.awt.event.KeyEvent.VK_ESCAPE;
            case SWT.ARROW_LEFT -> java.awt.event.KeyEvent.VK_LEFT;
            case SWT.ARROW_RIGHT -> java.awt.event.KeyEvent.VK_RIGHT;
            case SWT.ARROW_UP -> java.awt.event.KeyEvent.VK_UP;
            case SWT.ARROW_DOWN -> java.awt.event.KeyEvent.VK_DOWN;
            default -> throw new AssertionError("NativeInput.key has no XTest mapping for SWT key code " + keyCode
                    + ": add it to robotKey");
        };
        java.awt.Robot robot;
        try {
            robot = new java.awt.Robot();
        } catch (java.awt.AWTException | RuntimeException unavailable) { // HeadlessException is a RuntimeException
            return false;
        }
        robot.keyPress(awtKey);
        robot.keyRelease(awtKey);
        return true;
    }

    private static final String FOREGROUND_ADVICE = "On Windows, keep the workbench in front while the UI tests "
            + "run: Windows does not let a background process take the foreground, so forceActive() cannot fix "
            + "this from inside the test.";

    private static final String ASLEEP_ADVICE = "Or the screen was asleep: the first gesture of the run moved the "
            + "pointer for " + WAKE_MILLIS / 1000 + " s to wake a screen saver or a display in power saving, and a "
            + "locked session cannot be woken from inside the test.";

    /**
     * Once per run, before the first gesture: moves the pointer a few pixels back and forth around {@code near}
     * until {@code awake} holds (asked on the UI thread: a control of this workbench under the pointer for a click
     * or drag, keyboard focus in it for a key), for at most {@link #WAKE_MILLIS}, and leaves it at {@code near}.
     * It never fails: if the display does not come back, the gesture's own check reports what is in the way.
     * Repeated moves, not one, because a screen saver ignores a move that goes nowhere and may take more than
     * one to notice. A display that refuses to post is left to the gesture, which
     * skips.
     */
    private static void wake(Display display, Point near, BooleanSupplier awake) {
        if (woken) {
            return;
        }
        woken = true;
        long start = System.currentTimeMillis();
        for (int i = 0; System.currentTimeMillis() - start < WAKE_MILLIS; i++) {
            int offset = i % 2 == 0 ? 6 : -6;
            boolean posted = WorkbenchBotTest.onUiThread((Result<Boolean>) () ->
                    post(display, SWT.MouseMove, near.x + offset, near.y + offset, 0)
                            && post(display, SWT.MouseMove, near.x, near.y, 0));
            if (!posted) {
                return;
            }
            WorkbenchBotTest.bot.sleep(250);
            if (WorkbenchBotTest.onUiThread((Result<Boolean>) awake::getAsBoolean)) {
                if (i > 0) {
                    // Said only when the first round did not do it: the case this method exists for.
                    System.err.println("[vellum] native input: the display answered after " + (i + 1)
                            + " pointer rounds, " + (System.currentTimeMillis() - start) + " ms");
                }
                return;
            }
        }
        System.err.println("[vellum] native input: the display did not answer within " + WAKE_MILLIS + " ms");
    }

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
