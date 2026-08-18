package com.humanfactor.emf.repository.client.workspace.exchange;

import com.humanfactor.emf.repository.client.workspace.Protocol;
import com.humanfactor.emf.repository.client.workspace.ServerInfo;
import com.humanfactor.emf.repository.protocol.FormatVersion;
import com.humanfactor.emf.repository.version.VersionId;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Serializes a {@link WorkspaceExport} to a self-sealing byte bundle and back (spec §9.3, §9.6):
 * {@code <digest>\n<canonical>}. Decoding is a neutral text parse (no reflective deserialization of
 * domain objects) followed by a seal check — any tamper fails with {@link BundleIntegrityException}.
 */
public final class BundleCodec {

    public byte[] encode(WorkspaceExport export) {
        return (export.digest() + "\n" + export.canonical()).getBytes(StandardCharsets.UTF_8);
    }

    public WorkspaceExport decode(byte[] bundle) {
        try {
            String text = new String(bundle, StandardCharsets.UTF_8);
            int nl = text.indexOf('\n');
            if (nl < 0) throw new BundleIntegrityException("bundle has no seal line");
            String sealed = text.substring(0, nl);
            String canonical = text.substring(nl + 1);
            WorkspaceExport export = parse(canonical);
            if (!export.digest().equals(sealed)) {
                throw new BundleIntegrityException("seal mismatch — bundle was altered");
            }
            return export;
        } catch (BundleIntegrityException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new BundleIntegrityException("malformed bundle", e);
        }
    }

    private static WorkspaceExport parse(String canonical) {
        List<ServerInfo> servers = new ArrayList<>();
        List<ProjectEntry> projects = new ArrayList<>();
        List<BundledBlob> blobs = new ArrayList<>();
        FormatVersion fv = null;
        for (String line : canonical.split("\n", -1)) {
            String[] f = line.split("\t", -1);
            switch (f[0]) {
                case "vellum-export" -> {
                    String[] mm = f[1].split("\\.");
                    fv = FormatVersion.of(Integer.parseInt(mm[0]), Integer.parseInt(mm[1]));
                }
                case "SERVER" -> servers.add(new ServerInfo(f[1], f[2], Integer.parseInt(f[3]),
                        Protocol.valueOf(f[4]), f[5]));
                case "PROJECT" -> projects.add(new ProjectEntry(f[1], f[2], f[3],
                        f[4].equals("-") ? null : VersionId.of(f[4]),
                        null, // commitToken is not carried in the v1 bundle
                        WorkspaceExport.unb64(f[6]), WorkspaceExport.unb64(f[7]),
                        f[8].equals("-") ? null : WorkspaceExport.unb64(f[8])));
                case "BLOB" -> blobs.add(new BundledBlob(f[1], WorkspaceExport.unb64(f[2])));
                default -> throw new BundleIntegrityException("unknown bundle record: " + f[0]);
            }
        }
        if (fv == null) throw new BundleIntegrityException("bundle missing format header");
        return WorkspaceExport.of(fv, servers, projects, blobs);
    }
}
