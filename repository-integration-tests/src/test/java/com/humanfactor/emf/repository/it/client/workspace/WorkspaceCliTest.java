package com.humanfactor.emf.repository.it.client.workspace;

import com.humanfactor.emf.repository.server.RepositoryService;
import com.humanfactor.emf.repository.server.persistence.InMemoryPersistenceProvider;
import com.humanfactor.emf.repository.cli.InProcessServerConnection;
import com.humanfactor.emf.repository.client.workspace.ConnectionProvider;
import com.humanfactor.emf.repository.client.workspace.WorkspaceCli;
import com.humanfactor.emf.repository.client.workspace.WorkspaceSdk;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P5 (spec §12): the scriptable CLI over the WorkspaceSdk — end-to-end and durable across restart. */
class WorkspaceCliTest {

    private final Map<String, RepositoryService> servers = new HashMap<>();
    private final ConnectionProvider provider =
            (server, session) -> InProcessServerConnection.of(servers.get(server.id()));

    /**
     * Every SDK this class opens, so {@link #closeWorkspaces()} can release them.
     *
     * <p>The CLI wraps its SDK and does not expose it, so a test driving the CLI has nothing to close — which is
     * why these leaked their pending-log handles until {@code NoLeakedPendingLogHandles} said so. Tracking them
     * here keeps the tests reading as CLI sessions rather than as handle bookkeeping.
     */
    private final List<WorkspaceSdk> opened = new ArrayList<>();

    @AfterEach
    void closeWorkspaces() {
        opened.forEach(WorkspaceSdk::close);
        opened.clear();
    }

    private WorkspaceCli cli(Path root) {
        servers.putIfAbsent("s1", new RepositoryService(new InMemoryPersistenceProvider()));
        return new WorkspaceCli(track(WorkspaceSdk.open(root, provider)));
    }

    private WorkspaceSdk track(WorkspaceSdk sdk) {
        opened.add(sdk);
        return sdk;
    }

    @Test void scriptedFlowRoutesThroughTheSdk(@TempDir Path root) {
        WorkspaceCli cli = cli(root);

        assertEquals("added server s1", cli.execute("remote add s1 host 8443 main"));
        assertEquals("s1 host:8443/main", cli.execute("remote list"));
        assertEquals("shared proj as a", cli.execute("share s1 proj a"));
        assertEquals("using a", cli.execute("use a"));

        assertEquals("created folder Fiction", cli.execute("mkdir Fiction"));
        assertEquals("created model Fiction/Grimm", cli.execute("newmodel Fiction/Grimm"));
        assertEquals("created model Fiction/Andersen", cli.execute("newmodel Fiction/Andersen"));

        assertEquals("Grimm\nAndersen", cli.execute("ls Fiction"));
        assertEquals("Fiction/\n  Grimm\n  Andersen", cli.execute("tree"));
        assertEquals("Fiction/Andersen", cli.execute("find andersen"));

        // collision on move (no-clobber), then resolved by an on-conflict strategy
        cli.execute("newmodel Grimm");
        assertTrue(cli.execute("mv Grimm Fiction").startsWith("collision:"));
        assertEquals("moved Grimm -> Fiction", cli.execute("mv Grimm Fiction --on-conflict rename"));

        assertEquals("commit a: COMMITTED", cli.execute("commit a checkpoint"));
    }

    @Test void stateIsDurableAcrossARestart(@TempDir Path root) {
        servers.putIfAbsent("s1", new RepositoryService(new InMemoryPersistenceProvider()));
        WorkspaceSdk firstSdk = track(WorkspaceSdk.open(root, provider));
        WorkspaceCli first = new WorkspaceCli(firstSdk);
        first.execute("remote add s1 host 8443 main");
        first.execute("share s1 proj a");
        first.execute("use a");
        first.execute("mkdir Fiction");
        first.execute("newmodel Fiction/Grimm");
        assertEquals("commit a: COMMITTED", first.execute("commit a init"));

        // a fresh CLI over the same root: registry restored, project opens offline
        firstSdk.close(); // the restarted CLI is a new process; the old one does not still hold pending.log
        WorkspaceCli restarted = new WorkspaceCli(track(WorkspaceSdk.open(root, provider)));
        assertEquals("a -> proj @v1", restarted.execute("projects"));
        assertEquals("using a", restarted.execute("use a"));
        assertEquals("Grimm", restarted.execute("ls Fiction"));
    }

    @Test void directoryCommandsRequireACurrentProject(@TempDir Path root) {
        WorkspaceCli cli = cli(root);
        assertTrue(cli.execute("ls").startsWith("error:"), "no current project selected");
        assertEquals("unknown command: frobnicate", cli.execute("frobnicate x"));
    }
}
