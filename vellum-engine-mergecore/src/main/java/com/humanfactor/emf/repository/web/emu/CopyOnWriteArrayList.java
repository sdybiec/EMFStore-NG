package com.humanfactor.emf.repository.web.emu;

/**
 * A minimal browser emulation of {@code java.util.concurrent.CopyOnWriteArrayList} (ADR 0015 phase 2.8). The KIE J2CL
 * JRE does not emulate {@code java.util.concurrent}, and super-sourcing into that package is walled by JPMS, so this
 * emulation lives in a normal package and the merge-core copy's references are rewritten to it by the pom's
 * token-replace step. A single-threaded Web Worker needs no copy-on-write semantics, so this is a plain
 * {@link java.util.ArrayList} subclass — behaviourally identical for one thread.
 */
public class CopyOnWriteArrayList<E> extends java.util.ArrayList<E> {

  public CopyOnWriteArrayList() {
    super();
  }

  public CopyOnWriteArrayList(java.util.Collection<? extends E> c) {
    super(c);
  }
}
