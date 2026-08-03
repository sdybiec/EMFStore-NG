package com.humanfactor.emf.repository.security;

/** User credentials presented at login (spec §10). */
public record Credentials(String username, String password) {
}
