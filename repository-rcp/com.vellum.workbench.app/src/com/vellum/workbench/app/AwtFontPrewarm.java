package com.vellum.workbench.app;

import java.awt.GraphicsEnvironment;

/**
 * Pre-warms the AWT/Java2D font subsystem on a background thread at startup, so it does <em>not</em> stall the SWT UI
 * thread later.
 *
 * <p><b>Why this exists.</b> SWT rasterizes SVG icons through the bundled JSVG library. The first time JSVG lays out an
 * SVG that contains text, it asks Java2D for the list of installed font families
 * ({@link GraphicsEnvironment#getAvailableFontFamilyNames()}). On Windows the <em>first</em> such call triggers a cold
 * enumeration that opens and verifies every font file on the machine — a well-known multi-second Java2D cold-start cost.
 * Because the workbench's first SVG icon (the trim bar's progress control, and our own toolbar icons) is rendered on the
 * UI thread <em>during startup</em>, that whole scan runs synchronously on the display thread and the workbench appears
 * frozen for several seconds — long enough for {@link UiFreezeWatchdog} to fire. The blocking frame is
 * {@code SunFontManager.loadFontFiles → registerFontsInDir → RandomAccessFile.open0}, reached from
 * {@code JSVGRasterizer → FontResolver$FontFamiliesCache.<clinit> → getAvailableFontFamilyNames}.
 *
 * <p><b>What this does.</b> It performs that same one-time-per-JVM enumeration eagerly, on a daemon thread, before the
 * workbench renders. The scan then overlaps the rest of startup (OSGi bundle activation, workbench construction) instead
 * of blocking the UI thread. By the time SWT rasterizes its first SVG, the family list is already cached, so JSVG's font
 * resolution returns immediately; in the worst case the UI thread only waits for the tail of a scan already in flight on
 * the shared {@code Win32FontManager} lock, rather than paying for the whole scan itself. It never changes rendering:
 * it calls exactly the API JSVG calls, with the same (non-headless) defaults, so the cache it populates is the one JSVG
 * reads. Purely a warm-up — it is wrapped so that any failure (or a headless/font-less environment) is swallowed and
 * startup proceeds unchanged. Set {@code -Dvellum.font.prewarm=false} to skip it.
 */
final class AwtFontPrewarm {

    private static final System.Logger LOG = System.getLogger(AwtFontPrewarm.class.getName());

    private AwtFontPrewarm() {
    }

    /**
     * Kick off the font enumeration on a background daemon thread and return immediately. Safe to call once, as early
     * in startup as possible, so the scan has the most time to overlap the rest of the launch.
     */
    static void start() {
        if ("false".equalsIgnoreCase(System.getProperty("vellum.font.prewarm"))) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            return; // no display: SWT's SVG rasterizer will not run, so there is nothing to warm
        }
        Thread thread = new Thread(AwtFontPrewarm::warmUp, "vellum-font-prewarm");
        thread.setDaemon(true);
        // Below normal priority: this is opportunistic work that must not steal the CPU from the UI coming up.
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        thread.start();
    }

    private static void warmUp() {
        try {
            long startNanos = System.nanoTime();
            // Exactly what JSVG's FontResolver does on first SVG-text layout — this forces the one-time Windows font
            // registration now, off the UI thread, and populates the very cache JSVG will later read.
            String[] families = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames();
            long ms = (System.nanoTime() - startNanos) / 1_000_000;
            int count = families == null ? 0 : families.length;
            LOG.log(System.Logger.Level.INFO,
                    () -> "[vellum] AWT font families pre-warmed off the UI thread: " + count + " families in " + ms
                            + " ms (SVG icon rendering will not stall the UI thread on the first paint)");
        } catch (Throwable warmupFailed) {
            // A warm-up must never affect startup. If font enumeration fails here, JSVG will simply do it lazily the
            // way it did before — no worse than not warming at all. Record it and move on.
            try {
                LOG.log(System.Logger.Level.WARNING,
                        () -> "[vellum] AWT font pre-warm failed (harmless — fonts will load lazily on first render)",
                        warmupFailed);
            } catch (Throwable ignored) {
                // never let logging the warm-up failure throw
            }
        }
    }
}
