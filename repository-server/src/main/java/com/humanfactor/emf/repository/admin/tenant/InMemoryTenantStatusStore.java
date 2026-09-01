package com.humanfactor.emf.repository.admin.tenant;

import com.humanfactor.emf.repository.api.admin.TenantStatus;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Node-local {@link TenantStatusStore} — the default for a node with no datasource, and for tests. */
public final class InMemoryTenantStatusStore implements TenantStatusStore {

    private final Map<String, TenantStatus> status = new ConcurrentHashMap<>();

    @Override
    public TenantStatus status(String tenant) {
        return status.get(tenant);
    }

    @Override
    public void put(String tenant, TenantStatus value) {
        status.put(tenant, value);
    }

    @Override
    public TenantStatus putIfAbsent(String tenant, TenantStatus value) {
        return status.putIfAbsent(tenant, value);
    }
}
