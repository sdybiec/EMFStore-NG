package com.humanfactor.emf.repository.server.crypto;

import com.humanfactor.emf.repository.crypto.EscrowVault;
import com.humanfactor.emf.repository.crypto.InMemoryEscrowVault;

/** {@link InMemoryEscrowVault} against the shared contract — the dependency-free stand-in. */
class InMemoryEscrowVaultConformanceTest extends EscrowVaultContract {

    private final EscrowVault vault = new InMemoryEscrowVault();

    @Override
    protected EscrowVault vault() {
        return vault;
    }
}
