package com.humanfactor.emf.repository.api.admin;

/**
 * A neutral admin DTO (spec §13; ADR&nbsp;0003) describing a local-store user for the operator listing surface:
 * the username and whether the account may currently log in. Carries <em>no</em> password material — the
 * verifier never leaves the server.
 */
public record UserAccount(String username, boolean enabled) {
}
