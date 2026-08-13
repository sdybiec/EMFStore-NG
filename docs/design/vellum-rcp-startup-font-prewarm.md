# Vellum Workbench — Note: SVG-icon startup freeze & the AWT font pre-warm

- **Status:** Implemented + verified
- **Parent:** [vellum-rcp-scaffolding-and-shell.md](vellum-rcp-scaffolding-and-shell.md) (§4, application start)
- **Code:** `com.vellum.workbench.app/…/AwtFontPrewarm.java`, called first in
  `WorkbenchApplication.start(...)`; symptom surfaced by `UiFreezeWatchdog`.

## Symptom

On launch, the workbench appeared **frozen for ~8 s** while the process stayed alive. There was no exception —
`installUncaughtExceptionLogger` catches nothing because a hang throws nothing. The only artifact was the
`UiFreezeWatchdog` thread dump: `UI THREAD FROZEN — unresponsive for ~8036 ms`, repeated on the re-dump interval.

## Root cause

The watchdog dump named it exactly. Reading the `main` (UI) thread bottom-up during startup:

```
WorkbenchApplication.start → PlatformUI.createAndRunWorkbench
 → TrimBarRenderer / ProgressRegion              (rendering the trim bar during startup)
 → TrimUtil.<clinit> → ImageRegistry.get          (loading an SVG icon)
 → SWT JSVGRasterizer.rasterizeSVG                (SWT's SVG support → the bundled JSVG library)
 → JSVG FontResolver$FontFamiliesCache.<clinit>
 → SunGraphicsEnvironment.getAvailableFontFamilyNames
 → SunFontManager.loadFontFiles → registerFontsInDir
 → RandomAccessFile.open0 (Native Method)         ← stuck here, opening/verifying every font file
```

SWT rasterizes SVG icons through the bundled **JSVG** library. The first time JSVG lays out an SVG that contains
text, it asks Java2D for the installed font families. On Windows the **first** `getAvailableFontFamilyNames()`
triggers a cold enumeration that opens and verifies *every* font file on the machine — a well-known multi-second
Java2D cold start. Because the workbench's first SVG icon (the trim bar's progress control, and our own toolbar
icons `start.svg`/`stop.svg`) paints on the **UI thread during startup**, the entire scan ran synchronously on the
display thread. The `- locked sun.awt.Win32FontManager` / `TrueTypeFont` monitors in the dump confirm the one-time
font-registration path. It is **one-time-per-JVM** — JSVG caches the family list after the first resolve.

Not the tree, the model, or any recent change — a platform/Java2D cold-start cost, on the wrong thread.

## Fix

`AwtFontPrewarm.start()` runs that same enumeration **eagerly, on a low-priority daemon thread**, as the very
first step of `WorkbenchApplication.start(...)` — before the display is created. The scan then overlaps the rest
of the launch (OSGi activation, workbench construction) instead of blocking the display thread, and the family
list is already cached by the time the first SVG icon paints. If the scan is still in flight when the UI thread
reaches its first SVG, the UI thread waits only for the tail on the shared `Win32FontManager` lock rather than
paying for the whole scan.

It calls **exactly** the API JSVG calls (`GraphicsEnvironment.getLocalGraphicsEnvironment()
.getAvailableFontFamilyNames()`), with the same non-headless defaults, so it populates the same cache JSVG reads —
no rendering change. Guards: skipped when `GraphicsEnvironment.isHeadless()` (SWT does not rasterize SVG headless,
so there is nothing to warm) and disable-able with `-Dvellum.font.prewarm=false`. Any failure is swallowed on the
daemon thread; startup proceeds identically to before the fix.

`java.awt` is a `java.*` package (always boot-delegated in OSGi) and `java.desktop` is already in the runtime
(SWT's SVG support pulls in JSVG/AWT regardless), so the fix adds no bundle dependency and no new class of AWT/SWT
interaction — it only moves initialization that already happens to an earlier, off-UI moment.

## Verification

The RCP bundle is *authored-not-compiled* (no Maven target platform), so the fix was verified by (1) a JDK-only
compile of `AwtFontPrewarm` and (2) driving the **real** class from a same-package harness across the three
startup configurations, plus an environment-independent overlap demo. Observed results:

| Scenario | Config | `start()` return | Background thread | Verdict |
|---|---|---|---|---|
| Warm path | `-Djava.awt.headless=false` | 25 ms | `vellum-font-prewarm`, daemon, priority 4 (`NORM−1`), terminates cleanly | **PASS** |
| Opt-out | `-Dvellum.font.prewarm=false` | 24 ms | none spawned | **PASS** |
| Headless | `-Djava.awt.headless=true` | 25 ms | none spawned (guard skips) | **PASS** |
| Overlap demo | scan modeled as 2000 ms | 6 ms | first "SVG paint" at t+6 ms; scan finished at t+2007 ms, off-thread | **PASS** |

Non-regression conclusions:

- **Caller is never blocked** — `start()` returns in low-ms in every configuration; it only creates a daemon and
  returns.
- **Failure-isolated** — the warm-path run had *no X server*, so the enumeration hit a hard `java.awt.AWTError`;
  it was caught on the daemon thread and never reached `start()`. Worst-case proof that a warm-up failure leaves
  startup unaffected (fonts fall back to lazy loading exactly as before).
- **JVM shutdown unaffected** — the thread is a daemon, so it cannot hold the process open.
- **No behavioral/rendering change** — same API, same defaults, same cache JSVG reads.
- **Two escape hatches** — the `isHeadless()` guard and `-Dvellum.font.prewarm=false`.
