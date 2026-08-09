package com.humanfactor.emf.repository.client.workspace.credential.keychain;

import java.util.Optional;

/** SPI seam over the platform secret store (Keychain / Cred Mgr / libsecret) — provided dep (spec §13.3). */
public interface NativeKeychain {
    void set(String service, String account, char[] secret);
    Optional<char[]> get(String service, String account);
    void remove(String service, String account);
}
