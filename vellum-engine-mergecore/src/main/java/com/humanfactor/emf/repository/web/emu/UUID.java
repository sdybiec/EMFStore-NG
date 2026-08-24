package com.humanfactor.emf.repository.web.emu;

/**
 * A minimal browser emulation of {@code java.util.UUID} (ADR 0015 phase 2.8) — the KIE J2CL JRE does not emulate it,
 * and JPMS blocks super-sourcing into {@code java.util}. It lives in a normal package; the merge-core copy's
 * {@code java.util.UUID} references are rewritten to this type by the pom's token-replace step. Only {@link #toString}
 * and the two factory forms the id/token minting uses are provided; the merge-algebra parity corpus never mints ids
 * (fixtures use fixed {@code ModelElementId.fromString}), so these are linked but not executed by the gate.
 */
public final class UUID {

  private final String value;

  private UUID(String value) {
    this.value = value;
  }

  /** A v4-style random id from {@code Math.random} (not cryptographically strong; unused by the parity gate). */
  public static UUID randomUUID() {
    return new UUID(hex(8) + "-" + hex(4) + "-4" + hex(3) + "-" + hex(4) + "-" + hex(12));
  }

  /** A deterministic id derived from the bytes (a simple digest; unused by the parity gate). */
  public static UUID nameUUIDFromBytes(byte[] name) {
    int h = 0;
    for (byte b : name) {
      h = h * 31 + b;
    }
    String base = Integer.toHexString(h);
    while (base.length() < 12) {
      base = "0" + base;
    }
    return new UUID(base.substring(0, 8) + "-" + base.substring(8, 12) + "-4000-8000-000000000000");
  }

  private static String hex(int digits) {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < digits; i++) {
      sb.append(Integer.toHexString((int) (Math.random() * 16)));
    }
    return sb.toString();
  }

  @Override
  public String toString() {
    return value;
  }
}
