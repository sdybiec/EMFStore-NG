package com.humanfactor.emf.repository.web.emu;

/**
 * A minimal browser emulation of {@code java.time.Instant} (ADR 0015 phase 2.8). The KIE J2CL JRE does not emulate
 * {@code java.time}, and super-sourcing a class into {@code java.time} is walled by the JDK's JPMS
 * ({@code package exists in another module: java.base}). So instead this emulation lives in a normal package, and the
 * merge-core copy has its {@code java.time.Instant} references rewritten to this type by a build-time token replace
 * (see the module pom's {@code maven-antrun-plugin} step). It exists only in this browser module; the desktop/server
 * keep the real JDK {@code Instant}.
 *
 * <p>Backed by epoch seconds + nanos. {@link #parse}/{@link #toString} use a self-consistent epoch form, not
 * ISO-8601.
 *
 * <h2>That divergence was load-bearing, and it is not any more</h2>
 * This class note used to say the parity corpus carried no {@code Instant} values, so these methods were "linked
 * but not executed by the gate". Both halves were true and the conclusion drawn from them was wrong: the codec
 * <em>did</em> call {@link #parse} on every {@code t} attribute it decoded, and it was handed ISO text by the
 * server. **A project containing a date attribute could not be decoded in the browser at all** — the first
 * {@code t} fixture ever added to the corpus made the merge core throw
 * {@code Instant.parse: unsupported form in the browser merge core: 1970-01-01T00:00:00Z}.
 *
 * <p>The fix is in {@code WireCodec}, not here: an {@code Instant} now travels as
 * {@code <epochSecond>:<nano>} — two integers and no calendar — so neither runtime's date formatter is on the
 * wire. {@link #parse} and {@link #toString} are consequently no longer reached by the codec at all, which is
 * what the old note claimed and is now actually true.
 *
 * <p>The lesson generalises past this class, and {@code web/emu/UUID} is the case to compare it against. That
 * one's hash deliberately differs from MD5 and is safe, because nothing compares a UUID across the boundary.
 * The test is not "is this emulation faithful?" but <b>"does anything carry this type's output across?"</b> —
 * and for {@code Instant} the answer was yes, through a value kind nobody had put in a fixture.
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
