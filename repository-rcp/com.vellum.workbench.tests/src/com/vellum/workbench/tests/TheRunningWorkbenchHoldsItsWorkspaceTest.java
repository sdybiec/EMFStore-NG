package com.vellum.workbench.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.vellum.workbench.ui.PlatformLocations;
import com.vellum.workbench.ui.WorkspaceLock;
import java.net.URL;
import java.util.Optional;
import org.eclipse.core.runtime.Platform;
import org.eclipse.osgi.service.datalocation.Location;
import org.junit.Test;

/**
 * <b>The running workbench holds its workspace, so a second claim on it is refused.</b>
 *
 * <p>Until {@code WorkspaceLock}, no Vellum application locked its instance area, and two copies of a product
 * started without {@code -data} shared one workspace silently, including the Local Vellum run-record that the
 * second copy's startup reconcile would act on.
 *
 * <p>The second claim is made from <em>inside</em> this workbench, through a second {@link Location} over the
 * same directory, so it stands in for a second process without launching one. That is what makes it cheap enough
 * to run on every build. It is a stand-in, not the real thing: Equinox locks through a {@code FileChannel}, and a
 * second process meets an OS-level lock, where this meets the JVM's own bookkeeping for a lock it already holds.
 * The two-process case was checked by hand with the built product when this was written, and the ledger records
 * that run. Without the lock, the second claim here is granted and the first assertion fails.
 */
public final class TheRunningWorkbenchHoldsItsWorkspaceTest {

    @Test
    public void aSecondClaimOnTheRunningWorkspaceIsRefusedAndNamesIt() throws Exception {
        Location running = Platform.getInstanceLocation();
        assertNotNull("this workbench has no instance location, so there is no workspace to hold", running);
        URL url = running.getURL();
        assertNotNull("this workbench's instance location has no URL", url);

        Location second = running.createLocation(null, url, false);
        second.set(url, false);
        try {
            Optional<WorkspaceLock.Refusal> refused = WorkspaceLock.acquire(second);
            assertTrue("a second claim on the workspace this workbench is running in was granted, so nothing holds "
                    + "it — two instances could share " + url, refused.isPresent());
            assertEquals("Workspace in use", refused.get().title());
            String path = PlatformLocations.toPath(url).toString();
            assertTrue("the refusal must name the workspace, so the reader knows which one to change: "
                    + refused.get().message(), refused.get().message().contains(path));
            assertTrue("the refusal must say how to start with another workspace: " + refused.get().message(),
                    refused.get().message().contains("-data"));
        } finally {
            second.release(); // a no-op when it never locked; gives the lock back in the defect's case
        }
    }
}
