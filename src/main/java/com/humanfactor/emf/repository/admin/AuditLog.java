package com.humanfactor.emf.repository.admin;

import java.util.List;

/** Append-only, queryable audit log of privileged actions (spec §13.5). */
public interface AuditLog {

    void record(AuditEvent event);

    List<AuditEvent> events();
}
