package com.humanfactor.emf.repository.web.emu;

/**
 * A minimal browser emulation of {@code java.time.Instant} (ADR 0015 phase 2.8). The KIE J2CL JRE does not emulate
 * {@code java.time}, and super-sourcing a class into {@code java.time} is walled by the JDK's JPMS
 * ({@code package exists in another module: java.base}). So instead this emulation lives in a normal package, and the
 * merge-core copy has its {@code java.time.Instant} references rewritten to this type by a build-time token replace
 * (see the module pom's {@code maven-antrun-plugin} step). It exists only in this browser module; the desktop/server
 * keep the real JDK {@code Instant}.
 *
 * <p>Backed by epoch seconds + nanos. The merge-algebra parity corpus carries no {@code Instant} values, so these
 * methods are linked but not executed by the gate; {@link #parse}/{@link #toString} use a self-consistent epoch form,
 * not ISO-8601.
 */
public final class Instant implements Comparable<Instant> {

  public static final Instant EPOCH = new Instant(0L, 0);

  private final long seconds;
  private final int nanos;

  private Instant(long seconds, int nanos) {
    this.seconds = seconds;
    this.nanos = nanos;
  }

  public static Instant ofEpochSecond(long epochSecond) {
    return new Instant(epochSecond, 0);
  }

  public static Instant ofEpochSecond(long epochSecond, long nanoAdjustment) {
    return new Instant(epochSecond + nanoAdjustment / 1_000_000_000L, (int) (nanoAdjustment % 1_000_000_000L));
  }

  public static Instant ofEpochMilli(long epochMilli) {
    return new Instant(epochMilli / 1000L, (int) ((epochMilli % 1000L) * 1_000_000L));
  }

  public long getEpochSecond() {
    return seconds;
  }

  public int getNano() {
    return nanos;
  }

  public long toEpochMilli() {
    return seconds * 1000L + nanos / 1_000_000L;
  }

  public boolean isBefore(Instant other) {
    return compareTo(other) < 0;
  }

  public boolean isAfter(Instant other) {
    return compareTo(other) > 0;
  }

  @Override
  public int compareTo(Instant other) {
    if (seconds != other.seconds) {
      return seconds < other.seconds ? -1 : 1;
    }
    if (nanos != other.nanos) {
      return nanos < other.nanos ? -1 : 1;
    }
    return 0;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof Instant)) {
      return false;
    }
    Instant other = (Instant) o;
    return seconds == other.seconds && nanos == other.nanos;
  }

  @Override
  public int hashCode() {
    return (int) (seconds ^ (seconds >>> 32)) * 51 + nanos;
  }

  /** A self-consistent epoch form (round-trips with {@link #parse}); not ISO-8601 — see the class note. */
  @Override
  public String toString() {
    return "epoch:" + seconds + ":" + nanos;
  }

  /** Parses the {@link #toString} form. Not a general ISO-8601 parser — see the class note. */
  public static Instant parse(CharSequence text) {
    String s = text.toString();
    if (s.startsWith("epoch:")) {
      int a = s.indexOf(':');
      int b = s.indexOf(':', a + 1);
      long sec = Long.parseLong(s.substring(a + 1, b));
      int nano = Integer.parseInt(s.substring(b + 1));
      return new Instant(sec, nano);
    }
    throw new IllegalArgumentException("Instant.parse: unsupported form in the browser merge core: " + s);
  }
}
