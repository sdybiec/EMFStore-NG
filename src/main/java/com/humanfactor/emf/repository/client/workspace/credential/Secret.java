package com.humanfactor.emf.repository.client.workspace.credential;

/** A zeroable secret (password or refresh token); avoid interning in a String (spec §13). */
public record Secret(char[] value) {}
