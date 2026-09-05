package com.humanfactor.emf.repository.clientkit.testkit;

import com.humanfactor.emf.repository.clientkit.repo.RemoteProject;
import com.humanfactor.emf.repository.clientkit.repo.RemoteProjectDetails;
import com.humanfactor.emf.repository.clientkit.repo.RepositoryGateway;
import com.humanfactor.emf.repository.security.Role;
import com.humanfactor.emf.repository.security.SessionId;
import com.humanfactor.emf.repository.version.Branch;
import com.humanfactor.emf.repository.version.VersionId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A reusable in-memory {@link RepositoryGateway} for tests and offline development: a small project catalog seeded
 * via {@link #add}. Verified against {@link RepositoryGatewayContract}, so it behaves like the real
 * {@code HttpRepositoryGateway} — including the typed-confirmation guard on delete.
 *
 * <p><b>It is complete on purpose.</b> The six metamodel/history members of the seam are {@code default} methods that
 * throw, and this fake used to inherit every one of them: a downstream test that reached a metamodel through the kit's
 * own stand-in got {@code UnsupportedOperationException} and had to stand up a server instead. That is the shape where
 * a fake and the production binding diverge on <em>capability</em> rather than on behaviour, which no amount of
 * asserting on behaviour can catch. The contract now covers those members, so this implements them.
 */
public final class InMemoryRepositoryGateway implements RepositoryGateway {

    private final Map<String, RemoteProject> catalog = new LinkedHashMap<>();
    private final Map<String, List<String>> branches = new LinkedHashMap<>();
    private final Map<String, String> contentTypes = new LinkedHashMap<>(); // projectId → content-type (ADR 0014)
    private final Map<String, Map<String, Role>> grants = new LinkedHashMap<>(); // projectId → principal → role
    private final Map<String, byte[]> attachments = new LinkedHashMap<>();       // projectId → metamodel (B(i))
    private final Map<String, byte[]> catalogMetamodels = new LinkedHashMap<>(); // nsUri → metamodel (B(ii))

    /** Seed a project into the catalog (defaults to the trunk branch when none are given). Fluent. */
    public InMemoryRepositoryGateway add(String projectId, VersionId head, String... branchNames) {
        catalog.put(projectId, new RemoteProject(projectId, head));
        branches.put(projectId, branchNames.length == 0 ? List.of(Branch.DEFAULT) : List.of(branchNames));
        return this;
    }

    /** Record a project's content-type (ADR 0014), surfaced by {@link #details}. Fluent. */
    public InMemoryRepositoryGateway contentType(String projectId, String contentType) {
        contentTypes.put(projectId, contentType);
        return this;
    }

    /** Grant {@code principal} a role on {@code projectId}, surfaced by {@link #details} and {@link #roleOf}. Fluent. */
    public InMemoryRepositoryGateway grant(String projectId, String principal, Role role) {
        grants.computeIfAbsent(projectId, id -> new LinkedHashMap<>()).put(principal, role);
        return this;
    }

    @Override
    public RemoteProjectDetails details(SessionId session, String projectId) {
        RemoteProject project = catalog.get(projectId);
        VersionId head = project == null ? null : project.head();
        return new RemoteProjectDetails(projectId, head, "", "", branches(session, projectId),
                Map.copyOf(grants.getOrDefault(projectId, Map.of())), null, contentTypes.get(projectId));
    }

    @Override
    public List<RemoteProject> listProjects(SessionId session) {
        return new ArrayList<>(catalog.values());
    }

    @Override
    public List<String> branches(SessionId session, String projectId) {
        return branches.getOrDefault(projectId, List.of());
    }

    @Override
    public Role roleOf(SessionId session, String projectId, String principal) {
        return grants.getOrDefault(projectId, Map.of()).get(principal);
    }

    @Override
    public void deleteProject(SessionId session, String projectId, String confirmation) {
        if (!projectId.equals(confirmation)) {
            throw new IllegalArgumentException("confirmation must equal the project id");
        }
        catalog.remove(projectId);
        branches.remove(projectId);
        contentTypes.remove(projectId);
        grants.remove(projectId);
        attachments.remove(projectId);
    }

    @Override
    public void uploadMetamodel(SessionId session, String projectId, byte[] ecore) {
        attachments.put(projectId, ecore.clone());
    }

    @Override
    public byte[] downloadMetamodel(SessionId session, String projectId) {
        byte[] stored = attachments.get(projectId);
        return stored == null ? null : stored.clone();
    }

    /**
     * Publishes into the server-wide catalog, <b>append-only</b> — a namespace already publishing different bytes is
     * refused, exactly as a real node refuses it. A fake that accepted the repoint would be the more convenient one
     * and would let downstream code be written against a server behaviour that does not exist.
     */
    @Override
    public String publishMetamodel(SessionId session, String nsUri, byte[] ecore) {
        byte[] published = catalogMetamodels.get(nsUri);
        if (published != null && !Arrays.equals(published, ecore)) {
            throw new IllegalStateException("the catalog namespace " + nsUri + " already publishes a different "
                    + "metamodel, and a namespace pointer is append-only");
        }
        catalogMetamodels.put(nsUri, ecore.clone());
        return contentAddress(ecore);
    }

    @Override
    public byte[] fetchCatalogMetamodel(SessionId session, String nsUri) {
        byte[] stored = catalogMetamodels.get(nsUri);
        return stored == null ? null : stored.clone();
    }

    /**
     * The project's history as an opaque bundle. There is no version log behind this fake, so the bundle carries what
     * a re-import must reproduce: the head, the branches and the content-type. Callers treat a real bundle as opaque
     * too, and the contract asserts on what re-materialises rather than on the format, so the two stay interchangeable.
     */
    @Override
    public byte[] exportHistory(SessionId session, String projectId) {
        RemoteProject project = catalog.get(projectId);
        if (project == null) {
            throw new IllegalArgumentException("no such project: " + projectId);
        }
        String contentType = contentTypes.get(projectId);
        return (project.head().value() + "\n"
                + String.join(",", branches.getOrDefault(projectId, List.of(Branch.DEFAULT))) + "\n"
                + (contentType == null ? "" : contentType)).getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void importHistory(SessionId session, String projectId, byte[] bundle) {
        String[] parts = new String(bundle, StandardCharsets.UTF_8).split("\n", -1);
        if (parts.length < 2) {
            throw new IllegalArgumentException("not a history bundle this gateway wrote");
        }
        add(projectId, VersionId.of(parts[0]), parts[1].isBlank() ? new String[0] : parts[1].split(","));
        if (parts.length > 2 && !parts[2].isBlank()) {
            contentType(projectId, parts[2]);
        }
    }

    /** Lowercase hex SHA-256 — the same address a real catalog keys on, so the hashes are comparable. */
    private static String contentAddress(byte[] artifact) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(artifact);
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required of every JRE", impossible);
        }
    }
}
