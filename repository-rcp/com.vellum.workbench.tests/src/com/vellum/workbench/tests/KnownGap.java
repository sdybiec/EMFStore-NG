package com.vellum.workbench.tests;

/**
 * <b>A behaviour the tests can state and the product does not have yet</b>, asserted so that closing the gap is
 * noticed.
 *
 * <p>The gate cannot hold a red test, and a test written to pass today would have to assert the defect. That turns
 * the specification upside down and lets a later fix pass silently. This states the behaviour the product
 * <em>should</em> have, exactly as it will be asserted once it does, and inverts only the verdict:
 *
 * <ul>
 *   <li>while the desired assertion fails, the gap is open and the test passes;</li>
 *   <li>once it passes, this fails, naming the gap and the work that closed it, so the wrapper is removed and the
 *       assertion stands on its own.</li>
 * </ul>
 *
 * <p><b>It can pass for the wrong reason, so it is never used alone.</b> A desired assertion that fails because the
 * setup broke looks exactly like a gap that is still open. Every caller first asserts, plainly, the facts the gap
 * sits on top of: here, that the remote commit reached the project space and recorded nothing. Only the step those
 * facts do not reach goes inside.
 */
final class KnownGap {

    private KnownGap() {
    }

    /**
     * Passes while {@code desired} fails with an {@link AssertionError}; fails once it passes.
     *
     * @param gap      what the product does not do yet, as a reader would put it
     * @param closedBy the work expected to close it, so the failure says where to look
     * @param desired  the assertion as it will stand once the gap is closed
     */
    static void stillOpen(String gap, String closedBy, Runnable desired) {
        try {
            desired.run();
        } catch (AssertionError stillFailing) {
            return; // the gap is open, as recorded
        }
        throw new AssertionError("Known gap closed: " + gap + ". The assertion it wrapped now passes, presumably "
                + "because " + closedBy + " has landed. Remove this KnownGap.stillOpen so the assertion is made "
                + "directly, and update the test's notes.");
    }
}
