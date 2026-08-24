package com.humanfactor.emf.repository;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a member (or type) as host-only, so the J2CL browser transpile <b>strips</b> it — along with any imports it
 * alone uses — before compiling to JavaScript (ADR 0015 phase 2). J2CL matches this annotation by <i>simple name</i>,
 * so no GWT dependency is pulled in; at runtime on the JVM the annotation is a no-op (class-retained), so the desktop,
 * server, and CLI behaviour is unchanged.
 *
 * <p>Use it for the small number of filesystem/network convenience methods that sit on an otherwise browser-safe class
 * whose portable path goes through a seam instead — e.g. {@code ProjectSpace.enableDurability(Path)} (the browser uses
 * the {@code PendingLog} overload). It is the idiomatic alternative to forking the class into a J2CL-only source set.
 */
@Retention(RetentionPolicy.CLASS)
@Target({ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.TYPE})
public @interface GwtIncompatible {
}
