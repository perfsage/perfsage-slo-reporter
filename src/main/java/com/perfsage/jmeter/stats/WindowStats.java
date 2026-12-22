package com.perfsage.jmeter.stats;

import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloWindow;

/**
 * Aggregates of one label (or the whole run) over one window. Exact figures come from the
 * whole-run {@link ExactHistogram}; a steady-state window that excludes warmup buckets uses the
 * merged per-bucket sketches (exact ranks, values within 0.5 %).
 */
public final class WindowStats {

    private final SloWindow window;
    private final long count;
    private final long errors;
    private final long durationMs;
    private final boolean wholeRun;
    private final ExactHistogram exact;
    private final DdSketch sketch;
    private final double meanMs;

    WindowStats(SloWindow window, long count, long errors, long durationMs, boolean wholeRun,
                ExactHistogram exact, DdSketch sketch, double meanMs) {
        this.window = window;
        this.count = count;
        this.errors = errors;
        this.durationMs = durationMs;
        this.wholeRun = wholeRun;
        this.exact = exact;
        this.sketch = sketch;
        this.meanMs = meanMs;
    }

    static WindowStats empty(SloWindow window) {
        return new WindowStats(window, 0, 0, 0, true, new ExactHistogram(), null, Double.NaN);
    }

    public SloWindow window() {
        return window;
    }

    public long count() {
        return count;
    }

    public long errors() {
        return errors;
    }

    public long durationMs() {
        return durationMs;
    }

    /** True when the window covers every sample, so exact whole-run figures apply. */
    public boolean wholeRun() {
        return wholeRun;
    }

    /** True when percentiles come from exact per-millisecond counts (below 65.5 s). */
    public boolean exactPercentiles() {
        return exact != null;
    }

    public double errorRatePct() {
        return count == 0 ? 0.0 : errors * 100.0 / count;
    }

    public double successRatePct() {
        return count == 0 ? 0.0 : (count - errors) * 100.0 / count;
    }

    /** Samples per second over the window; 0 when the window has no duration. */
    public double throughputRps() {
        return durationMs <= 0 ? 0.0 : count / (durationMs / 1000.0);
    }

    /** Mean elapsed time (exact); NaN when unavailable (steady-state windows that exclude warmup). */
    public double meanMs() {
        return meanMs;
    }

    /** Smallest elapsed time (exact); NaN for empty or steady-state windows that exclude warmup. */
    public double minMs() {
        return exact == null || count == 0 ? Double.NaN : exact.min();
    }

    /** Largest elapsed time (exact); NaN for empty or steady-state windows that exclude warmup. */
    public double maxMs() {
        return exact == null || count == 0 ? Double.NaN : exact.max();
    }

    /** Percentile {@code p} (0..100) using {@code method}; NaN when the window is empty. */
    public double percentile(double p, PercentileMethod method) {
        if (exact != null) {
            return switch (method) {
                case NEAREST_RANK -> exact.nearestRank(p);
                case LINEAR -> exact.linear(p);
                case DDSKETCH -> exact.ddsketch(p);
            };
        }
        return switch (method) {
            case NEAREST_RANK -> sketch.nearestRank(p);
            case LINEAR -> sketch.linear(p);
            case DDSKETCH -> sketch.ddsketch(p);
        };
    }

    /** Count of samples with elapsed time {@code <= ms}. */
    public long countLe(double ms) {
        return exact != null ? exact.countLe(ms) : sketch.countLe(ms);
    }

    /** Apdex score for threshold {@code tMs} (satisfied {@code <= T}, tolerating {@code <= 4T}). */
    public double apdex(double tMs) {
        if (count == 0) {
            return 0.0;
        }
        long satisfied = countLe(tMs);
        long tolerating = countLe(4 * tMs) - satisfied;
        return (satisfied + tolerating * 0.5) / count;
    }
}
