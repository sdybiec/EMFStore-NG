/**
 * The project Permissions view-model (milestone M8, drill-down
 * {@code docs/design/vellum-rcp-local-server-and-acl.md}, Part B).
 * {@link com.humanfactor.emf.repository.clientkit.acl.PermissionsModel} lists and edits per-project role grants through the
 * {@link com.humanfactor.emf.repository.clientkit.acl.AclGateway} seam (the additive, ADMINISTER-gated project ACL API the
 * drill-down flags) and enforces the last-admin invariant client-side. Reuses the server
 * {@code com.humanfactor.emf.repository.security.Role} model. SWT-free and headless-testable.
 */
package com.humanfactor.emf.repository.clientkit.acl;
