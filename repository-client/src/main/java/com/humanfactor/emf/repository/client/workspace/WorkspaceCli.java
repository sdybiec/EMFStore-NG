package com.humanfactor.emf.repository.client.workspace;

import com.humanfactor.emf.repository.client.ProjectSpace;
import com.humanfactor.emf.repository.client.SyncResults.CommitResult;
import com.humanfactor.emf.repository.client.SyncResults.SyncResult;
import com.humanfactor.emf.repository.client.SyncResults.UpdateResult;
import com.humanfactor.emf.repository.client.workspace.directory.DirNode;
import com.humanfactor.emf.repository.merge.Decision;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryCollisionException;
import com.humanfactor.emf.repository.client.workspace.directory.DirectoryFacade;
import com.humanfactor.emf.repository.client.workspace.directory.FolderDeletePolicy;
import com.humanfactor.emf.repository.client.workspace.directory.NodeKind;
import com.humanfactor.emf.repository.client.workspace.directory.OnConflict;
import com.humanfactor.emf.repository.client.workspace.directory.SearchQuery;
import com.humanfactor.emf.repository.client.workspace.directory.SearchResult;
import com.humanfactor.emf.repository.merge.AbortOnHardConflictPolicy;
import com.humanfactor.emf.repository.model.InMemoryProject;
import com.humanfactor.emf.repository.model.ModelElementId;

import java.util.List;

/**
 * Headless, scriptable frontend over the {@link WorkspaceSdk} (spec §12, Tier A). Every mutating
 * command routes through the SDK, so it inherits offline durability and per-handle sync wiring.
 * {@link #execute(String)} returns output and is fully testable.
 */
public final class WorkspaceCli {

    private final WorkspaceSdk sdk;
    private String current; // the active project space for directory/edit commands

    public WorkspaceCli(WorkspaceSdk sdk) { this.sdk = sdk; }

    public String execute(String line) {
        String[] a = line.trim().split("\\s+");
        if (a.length == 0 || a[0].isEmpty()) return "";
        try {
            return switch (a[0]) {
                case "remote"   -> remote(a);
                case "share"    -> { sdk.share(a[1], a[2], a[3], new InMemoryProject()); yield "shared " + a[2] + " as " + a[3]; }
                case "checkout" -> { sdk.checkout(a[1], a[2], a[3]); yield "checked out " + a[2] + " as " + a[3]; }
                case "projects" -> projects();
                case "use"      -> { sdk.use(a[1]); current = a[1]; yield "using " + a[1]; }
                case "ls"       -> ls(a.length > 1 ? a[1] : "");
                case "tree"     -> tree(a.length > 1 ? a[1] : "");
                case "mkdir"    -> mkdir(a[1]);
                case "newmodel" -> newmodel(a[1]);
                case "mv"       -> mv(a);
                case "rm"       -> rm(a);
                case "find"     -> find(a);
                case "commit"    -> { CommitResult r = sdk.commit(a[1], rest(line, 2)); yield "commit " + a[1] + ": " + r.status(); }
                case "update"    -> update(a);
                case "conflicts" -> conflicts(a[1]);
                case "sync"      -> { SyncResult r = sdk.sync(a[1], rest(line, 2)); yield "sync " + a[1] + ": " + r.status(); }
                case "help"     -> help();
                default         -> "unknown command: " + a[0];
            };
        } catch (DirectoryCollisionException e) {
            return "collision: " + e.getMessage();
        } catch (RuntimeException e) {
            return "error: " + e.getMessage();
        }
    }

    // --- commands ---

    private String remote(String[] a) {
        if (a.length > 1 && a[1].equals("add")) {
            Protocol protocol = has(a, "--hessian") ? Protocol.HESSIAN : Protocol.HTTPS;
            sdk.addServer(a[2], a[3], Integer.parseInt(a[4]), protocol, a.length > 5 && !a[5].startsWith("--") ? a[5] : "");
            return "added server " + a[2];
        }
        StringBuilder sb = new StringBuilder();
        for (ServerInfo s : sdk.servers()) {
            line(sb, s.id() + " " + s.host() + ":" + s.port() + (s.repository().isEmpty() ? "" : "/" + s.repository()));
        }
        return trimmed(sb);
    }

    private String projects() {
        StringBuilder sb = new StringBuilder();
        for (ProjectSpaceHandle h : sdk.list()) {
            line(sb, h.localName() + " -> " + h.projectId() + " @" + (h.baseVersion() == null ? "-" : h.baseVersion().value()));
        }
        return trimmed(sb);
    }

    private String ls(String path) {
        StringBuilder sb = new StringBuilder();
        for (DirNode n : dir().list(path)) line(sb, n.name() + mark(n.kind()));
        return trimmed(sb);
    }

    private String tree(String path) {
        StringBuilder sb = new StringBuilder();
        renderTree(dir(), path, 0, sb);
        return trimmed(sb);
    }

    private void renderTree(DirectoryFacade dir, String path, int depth, StringBuilder sb) {
        for (DirNode n : dir.list(path)) {
            line(sb, "  ".repeat(depth) + n.name() + mark(n.kind()));
            if (n.kind() == NodeKind.FOLDER) renderTree(dir, n.path(), depth + 1, sb);
        }
    }

    private String mkdir(String path) {
        String[] pn = splitPath(path);
        dir().createFolder(pn[0], pn[1]);
        return "created folder " + path;
    }

    private String newmodel(String path) {
        String[] pn = splitPath(path);
        dir().createModel(pn[0], pn[1], null);
        return "created model " + path;
    }

    private String mv(String[] a) {
        DirectoryFacade dir = dir();
        ModelElementId id = dir.resolve(a[1]);
        dir.move(id, a[2], onConflictFlag(a), null);
        return "moved " + a[1] + " -> " + a[2];
    }

    private String rm(String[] a) {
        DirectoryFacade dir = dir();
        ModelElementId id = dir.resolve(a[1]);
        dir.delete(id, has(a, "-r") ? FolderDeletePolicy.CASCADE : FolderDeletePolicy.REQUIRE_EMPTY);
        return "removed " + a[1];
    }

    private String find(String[] a) {
        NodeKind kind = value(a, "--kind") == null ? null : NodeKind.valueOf(value(a, "--kind").toUpperCase());
        List<SearchResult> hits = dir().search(new SearchQuery(a[1], value(a, "--in"), kind, null));
        StringBuilder sb = new StringBuilder();
        for (SearchResult r : hits) line(sb, r.path());
        return trimmed(sb);
    }

    private String update(String[] a) {
        if (has(a, "--preview")) {
            MergePreview p = sdk.previewUpdate(a[1], new AbortOnHardConflictPolicy());
            return "preview " + a[1] + ": " + p.decisions().size() + " conflict(s), would " + p.status() + " (no changes made)";
        }
        UpdateResult r = sdk.update(a[1], new AbortOnHardConflictPolicy());
        return "update " + a[1] + ": " + r.status();
    }

    private String conflicts(String localName) {
        ProjectSpace ps = sdk.use(localName);
        ConflictSurface surface = new ConflictSurface();
        ConflictInbox box = sdk.conflicts(localName);
        StringBuilder sb = new StringBuilder();
        line(sb, box.decisions().size() + " conflict(s), " + box.softWarnings().size() + " warning(s)");
        for (Decision d : box.decisions()) {
            int blast = surface.localBlastRadius(d, ps.pendingOperations()).size();
            line(sb, "  HARD: " + surface.render(d, ps.project()) + " [drops " + blast + " local op(s) if incoming taken]");
        }
        for (String w : box.softWarnings()) line(sb, "  SOFT: " + w);
        return trimmed(sb);
    }

    private String help() {
        return String.join("\n",
                "remote add <id> <host> <port> [repo] [--hessian] | remote list",
                "share <server> <projectId> <name> | checkout <server> <projectId> <name> | projects | use <name>",
                "ls [path] | tree [path] | mkdir <path> | newmodel <path> | mv <src> <dest> [--on-conflict X] | rm <path> [-r] | find <q> [--in p] [--kind k]",
                "commit <name> <msg> | update <name> [--preview] | conflicts <name> | sync <name> <msg>");
    }

    // --- helpers ---

    private DirectoryFacade dir() {
        if (current == null) throw new IllegalStateException("no current project; run: use <name>");
        return sdk.dir(current);
    }

    private static String mark(NodeKind kind) { return kind == NodeKind.FOLDER ? "/" : ""; }

    private static void line(StringBuilder sb, String text) { sb.append(text).append('\n'); }

    private static String trimmed(StringBuilder sb) {
        String s = sb.toString();
        return s.isEmpty() ? "" : s.substring(0, s.length() - 1); // drop trailing newline
    }

    private static boolean has(String[] a, String flag) {
        for (String t : a) if (t.equals(flag)) return true;
        return false;
    }

    private static String value(String[] a, String flag) {
        for (int i = 0; i < a.length - 1; i++) if (a[i].equals(flag)) return a[i + 1];
        return null;
    }

    private static OnConflict onConflictFlag(String[] a) {
        String v = value(a, "--on-conflict");
        return v == null ? OnConflict.FAIL : OnConflict.valueOf(v.toUpperCase());
    }

    private static String[] splitPath(String path) {
        int i = path.lastIndexOf('/');
        return i < 0 ? new String[]{"", path} : new String[]{path.substring(0, i), path.substring(i + 1)};
    }

    private static String rest(String line, int from) {
        String[] t = line.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < t.length; i++) {
            if (i > from) sb.append(' ');
            sb.append(t[i]);
        }
        return sb.toString();
    }
}
