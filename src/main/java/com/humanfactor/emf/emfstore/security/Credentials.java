package com.humanfactor.emf.emfstore.security;

/** User credentials presented at login (spec §10). */
public record Credentials(String username, String password) {
}
