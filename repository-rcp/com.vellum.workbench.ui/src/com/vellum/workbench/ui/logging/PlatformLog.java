package com.vellum.workbench.ui.logging;

import java.util.function.Supplier;

import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceReference;
import org.osgi.service.log.Logger;
import org.osgi.service.log.LoggerFactory;

/**
 * The workbench's platform-logging seam (ADR 0010, follow-up 1): a thin adapter over the OSGi
 * {@link org.osgi.service.log.LoggerFactory Log Service} so background diagnostics reach the platform log — the Error
 * Log view, the {@code .log} file — without coupling to {@code org.eclipse.core.runtime}.
 *
 * <p><b>Why not {@code Platform.getLog}/ILog?</b> The Eclipse {@code ILog}/{@code IStatus} types live in
 * {@code org.eclipse.core.runtime}, a package <em>split</em> across several Equinox bundles, so importing it is
 * rejected on the JPMS module path ("accessible from more than one module") and drags the bundle back into the
 * split-package trap ADR 0010 avoids. The OSGi log API lives in {@code org.osgi.service.log}, which is <em>not</em>
 * split and is taken by {@code Import-Package}: <b>wire by contract, not by bundle</b>. That is the whole point of
 * this class — it is the concrete proof of the ADR 0010 pattern, replacing the earlier {@code System.Logger} stopgap.
 *
 * <p><b>Acquisition.</b> The sketch suggested Declarative Services; the workbench uses no DS (every bundle is
 * manifest-first with {@code plugin.xml}), so rather than add DS build tooling this resolves the {@code LoggerFactory}
 * on demand through {@link FrameworkUtil} — still purely {@code Import-Package}, no {@code Require-Bundle}. When no log
 * service is available (a plain unit context, or the bundle is not yet active) it <b>degrades to the JDK
 * {@link System.Logger}</b>, so a call is always safe and never null-checks at the call site. The log service is a
 * framework-lifetime singleton, so the resolved factory is cached and deliberately never unget.
 *
 * <p><b>One logger name, Equinox's.</b> The OSGi logger behind every instance is {@value #EQUINOX_LOGGER}, attributed
 * to the bundle of the class it was made for, and the class's name leads the message. Equinox's log writer takes
 * entries of every level from that name and only errors from any other, so a logger named for its class, which this
 * class used until {@code WhatPlatformLogWritesReachesTheLogFileTest}, wrote no INFO or WARN line to the Error Log at
 * all.
 *
 * <p><b>Messages are literal, not templates.</b> Callers pass pre-built strings (as {@code System.Logger} /
 * {@code java.util.logging} do), so every message is handed to the OSGi logger as the argument of a {@code "{}"} format
 * rather than as the format itself — otherwise a stray {@code {}} in the text (e.g. inside a formatted exception
 * message) would consume the {@code Throwable} as a substitution instead of recording it as the exception.
 */
public final class PlatformLog {

    private static volatile LoggerFactory loggerFactory;

    /**
     * The name of Equinox's own logger, the one {@code Platform.getLog} writes through. The platform log file, and so
     * the Error Log view, takes entries of every level from this name and only errors from any other: Equinox's log
     * writer checks the logger's name before its level. So every logger here is this one, attributed to its caller's
     * bundle, and the class it was made for goes into the message instead of the name.
     */
    static final String EQUINOX_LOGGER = "org.eclipse.equinox.logger";

    private final String name;
    private final Bundle owner;
    private volatile Logger osgiLogger;

    private PlatformLog(String name, Bundle owner) {
        this.name = name;
        this.owner = owner;
    }

    /** A logger named for {@code owner} (the usual form: {@code PlatformLog.forClass(Foo.class)}). */
    public static PlatformLog forClass(Class<?> owner) {
        return new PlatformLog(owner.getName(), FrameworkUtil.getBundle(owner));
    }

    /** A logger with an explicit name. */
    public static PlatformLog forName(String name) {
        return new PlatformLog(name, null);
    }

    // --- info / warn / error (the levels the workbench's background paths use) -----------------------------------

    // "{}" carries the pre-built message as an argument, so its text is never reparsed for placeholders and a trailing
    // Throwable is always recorded as the exception (see the class note).
    private static final String LITERAL = "{}";

    public void info(String message) {
        Logger logger = logger();
        if (logger != null) {
            logger.info(LITERAL, tagged(message));
        } else {
            System.getLogger(name).log(System.Logger.Level.INFO, message);
        }
    }

    /** The message is built only when INFO is enabled. */
    public void info(Supplier<String> message) {
        Logger logger = logger();
        if (logger != null) {
            if (logger.isInfoEnabled()) {
                logger.info(LITERAL, tagged(message.get()));
            }
        } else {
            System.getLogger(name).log(System.Logger.Level.INFO, message);
        }
    }

    public void warn(String message) {
        Logger logger = logger();
        if (logger != null) {
            logger.warn(LITERAL, tagged(message));
        } else {
            System.getLogger(name).log(System.Logger.Level.WARNING, message);
        }
    }

    /** The message is built only when WARNING is enabled. */
    public void warn(Supplier<String> message) {
        Logger logger = logger();
        if (logger != null) {
            if (logger.isWarnEnabled()) {
                logger.warn(LITERAL, tagged(message.get()));
            }
        } else {
            System.getLogger(name).log(System.Logger.Level.WARNING, message);
        }
    }

    public void warn(String message, Throwable thrown) {
        Logger logger = logger();
        if (logger != null) {
            logger.warn(LITERAL, tagged(message), thrown); // message -> {}, the trailing Throwable is the exception
        } else {
            System.getLogger(name).log(System.Logger.Level.WARNING, message, thrown);
        }
    }

    /** The message is built only when WARNING is enabled — for a hot or expensive-to-format path. */
    public void warn(Supplier<String> message, Throwable thrown) {
        Logger logger = logger();
        if (logger != null) {
            if (logger.isWarnEnabled()) {
                logger.warn(LITERAL, tagged(message.get()), thrown);
            }
        } else {
            System.getLogger(name).log(System.Logger.Level.WARNING, message, thrown);
        }
    }

    public void error(String message) {
        Logger logger = logger();
        if (logger != null) {
            logger.error(LITERAL, tagged(message));
        } else {
            System.getLogger(name).log(System.Logger.Level.ERROR, message);
        }
    }

    /** The message is built only when ERROR is enabled. */
    public void error(Supplier<String> message) {
        Logger logger = logger();
        if (logger != null) {
            if (logger.isErrorEnabled()) {
                logger.error(LITERAL, tagged(message.get()));
            }
        } else {
            System.getLogger(name).log(System.Logger.Level.ERROR, message);
        }
    }

    public void error(String message, Throwable thrown) {
        Logger logger = logger();
        if (logger != null) {
            logger.error(LITERAL, tagged(message), thrown);
        } else {
            System.getLogger(name).log(System.Logger.Level.ERROR, message, thrown);
        }
    }

    /** The message is built only when ERROR is enabled. */
    public void error(Supplier<String> message, Throwable thrown) {
        Logger logger = logger();
        if (logger != null) {
            if (logger.isErrorEnabled()) {
                logger.error(LITERAL, tagged(message.get()), thrown);
            }
        } else {
            System.getLogger(name).log(System.Logger.Level.ERROR, message, thrown);
        }
    }

    /** The message as the log shows it: the logger's name first, since the OSGi logger's name is Equinox's. */
    private String tagged(String message) {
        return "[" + name + "] " + message;
    }

    // --- service acquisition -------------------------------------------------------------------------------------

    /** This logger's OSGi delegate, resolved and cached on first use; {@code null} when no log service is available. */
    private Logger logger() {
        Logger cached = osgiLogger;
        if (cached == null) {
            LoggerFactory factory = loggerFactory();
            if (factory != null) {
                Bundle bundle = owner != null ? owner : FrameworkUtil.getBundle(PlatformLog.class);
                cached = factory.getLogger(bundle, EQUINOX_LOGGER, Logger.class);
                osgiLogger = cached;
            }
        }
        return cached;
    }

    /** The framework's {@link LoggerFactory} via {@link FrameworkUtil}, or {@code null} when not running under OSGi. */
    private static LoggerFactory loggerFactory() {
        LoggerFactory cached = loggerFactory;
        if (cached != null) {
            return cached;
        }
        Bundle bundle = FrameworkUtil.getBundle(PlatformLog.class);
        if (bundle == null) {
            return null; // not in an OSGi framework (e.g. a plain unit test) — caller falls back to System.Logger
        }
        BundleContext context = bundle.getBundleContext();
        if (context == null) {
            return null; // the bundle is not active yet
        }
        ServiceReference<LoggerFactory> reference = context.getServiceReference(LoggerFactory.class);
        if (reference == null) {
            return null; // no log service published
        }
        LoggerFactory factory = context.getService(reference); // singleton for the framework lifetime — never unget
        loggerFactory = factory;
        return factory;
    }
}
