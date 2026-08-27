package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.protocol.FormatVersion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * A sealed, portable workspace bundle — mirrors {@code MergeAuditExport} (spec §9.1): a deterministic
 * {@code canonical} text form and a {@code digest} that seals it. Binary payloads (project state,
 * pending ops, blobs) are base64 inside the canonical text, so the whole bundle is one sealed,
 * tamper-evident document. Never carries secrets or session tokens (spec §13.2).
 */
public record WorkspaceExport(FormatVersion formatVersion, List<ServerInfo> servers,
                              List<ProjectEntry> projects, List<BundledBlob> blobs,
                              String algorithm, String digest, String canonical) {

    /** The bundle format this build writes and accepts (offline-client spec §9.7). */
    public static final FormatVersion CURRENT = FormatVersion.of(1, 0);

    private static final String TAB = "\t";

    public static WorkspaceExport of(FormatVersion formatVersion, List<ServerInfo> servers,
                                     List<ProjectEntry> projects, List<BundledBlob> blobs) {
        String canonical = canonicalize(formatVersion, servers, projects, blobs);
        return new WorkspaceExport(formatVersion, servers, projects, blobs, "SHA-256",
                digest(canonical, "SHA-256"), canonical);
    }

    /** Detect any alteration against a digest held out-of-band (spec §9.3). */
    public boolean verify(String expectedDigest) {
        return digest(canonicalize(formatVersion, servers, projects, blobs), algorithm).equals(expectedDigest);
    }

    /** Self-consistency: the stored canonical and digest match a recomputation (spec §9.3). */
    public boolean isIntact() {
        String recomputed = canonicalize(formatVersion, servers, projects, blobs);
        return recomputed.equals(canonical) && digest(recomputed, algorithm).equals(digest);
    }

    // ---- canonical form (deterministic: sorted, base64 payloads) ----

    static String canonicalize(FormatVersion fv, List<ServerInfo> servers,
                               List<ProjectEntry> projects, List<BundledBlob> blobs) {
        StringBuilder sb = new StringBuilder();
        sb.append("vellum-export").append(TAB).append(fv.major()).append('.').append(fv.minor());
        servers.stream().sorted(Comparator.comparing(ServerInfo::id)).forEach(s ->
                sb.append('\n').append(row("SERVER", s.id(), s.host(), Integer.toString(s.port()),
                        s.protocol().name(), nz(s.repository()))));
        projects.stream().sorted(Comparator.comparing(ProjectEntry::projectId)).forEach(p ->
                sb.append('\n').append(row("PROJECT", p.projectId(), p.localName(), p.originServerId(),
                        p.baseVersion() == null ? "-" : p.baseVersion().value(),
                        p.commitToken() == null ? "-" : p.commitToken().value(),
                        b64(p.state()), b64(p.pending()), p.mergeAudit() == null ? "-" : b64(p.mergeAudit()))));
        Map<String, byte[]> deduped = new TreeMap<>();
        for (BundledBlob b : blobs) deduped.putIfAbsent(b.hash(), b.content());   // content-addressed dedup
        deduped.forEach((hash, content) -> sb.append('\n').append(row("BLOB", hash, b64(content))));
        return sb.toString();
    }

    static String digest(String canonical, String algorithm) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance(algorithm).digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String row(String... fields) {
        return String.join(TAB, fields);
    }

    static String b64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes == null ? new byte[0] : bytes);
    }

    static byte[] unb64(String s) {
        return Base64.getDecoder().decode(s);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    /** For debug/logging: a one-line summary without payloads. */
    public String summary() {
        return "WorkspaceExport{" + formatVersion + ", servers=" + servers.size()
                + ", projects=" + projects.stream().map(ProjectEntry::localName).collect(Collectors.joining(","))
                + ", blobs=" + blobs.size() + ", digest=" + digest.substring(0, Math.min(8, digest.length())) + "}";
    }
}
