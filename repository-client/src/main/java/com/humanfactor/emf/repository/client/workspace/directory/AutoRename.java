package com.humanfactor.emf.repository.client.workspace.directory;

import com.humanfactor.emf.repository.model.ModelElementId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Deterministic offline auto-rename: suffix a name with a short hash of the node's own id
 * (offline-client spec §6.5.5). Two independently-created nodes carry different ids, so their auto-names differ
 * and never re-collide on merge — unlike a counter suffix. Re-running is idempotent: a name that
 * already ends in its own-id suffix is left unchanged.
 */
public final class AutoRename {
    private AutoRename() {}

    public static String autoName(String name, ModelElementId id) {
        String suffix = "-" + shortHash(id.value());
        return name.endsWith(suffix) ? name : name + suffix;
    }

    private static String shortHash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
