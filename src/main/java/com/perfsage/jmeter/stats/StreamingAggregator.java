package com.perfsage.jmeter.stats;

import com.perfsage.jmeter.slo.SloWindow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming aggregation of JMeter samples with memory bounded by the number of labels, never by
 * the number of samples or the duration of the run.
 * <p>
 * Per label it keeps counters, an {@link ExactHistogram} for the whole run and a {@link CellSeries}
 * of per-bucket sketches for the steady-state window. Labels beyond {@code maxLabels} are pooled
 * into {@link #OTHER_LABELS}; distinct failure messages beyond {@code maxFailureReasons} are counted
 * under {@link #OTHER_FAILURES}. All methods are thread-safe.
 */
public final class StreamingAggregator {

    public static final String OVERALL = "*";
    public static final String OTHER_LABELS = "(other labels)";
    public static final String OTHER_FAILURES = "(other failure messages)";
    public static final int DEFAULT_MAX_LABELS = 500;
    public static final int DEFAULT_MAX_CELLS = 128;
    public static final int DEFAULT_MAX_FAILURE_REASONS = 100;

    private static final class LabelAggregate {
        long count;
        long errors;
        long sumElapsed;
        long minStart = Long.MAX_VALUE;
        long maxEnd = Long.MIN_VALUE;
        final ExactHistogram hist = new ExactHistogram();
        final CellSeries series;

        LabelAggregate(int maxCells) {
            series = new CellSeries(maxCells);
        }

        void add(long startMs, long elapsedMs, boolean success) {
            long e = Math.max(0, elapsedMs);
            count++;
            if (!success) {
                errors++;
            }
            sumElapsed += e;
            minStart = Math.min(minStart, startMs);
            maxEnd = Math.max(maxEnd, startMs + e);
            hist.add(e);
            series.add(startMs, e, success);
        }
    }

    private final int maxLabels;
    private final int maxCells;
    private final int maxFailureReasons;
    private final Map<String, LabelAggregate> labels = new LinkedHashMap<>();
    private final LabelAggregate overall;
    private final Map<String, Long> failureReasons = new LinkedHashMap<>();

    public StreamingAggregator() {
        this(DEFAULT_MAX_LABELS, DEFAULT_MAX_CELLS, DEFAULT_MAX_FAILURE_REASONS);
    }

    public StreamingAggregator(int maxLabels, int maxCells, int maxFailureReasons) {
        if (maxLabels < 1 || maxFailureReasons < 0) {
            throw new IllegalArgumentException("maxLabels must be >= 1 and maxFailureReasons >= 0, got "
                    + maxLabels + " and " + maxFailureReasons);
        }
        this.maxLabels = maxLabels;
        this.maxCells = maxCells;
        this.maxFailureReasons = maxFailureReasons;
        this.overall = new LabelAggregate(maxCells);
    }

    /**
     * Adds one sample.
     *
     * @param startMs        request start, Unix epoch milliseconds
     * @param elapsedMs      elapsed time in milliseconds
     * @param failureMessage counted for failed samples when not blank
     */
    public synchronized void add(String label, long startMs, long elapsedMs, boolean success, String failureMessage) {
        String key = label == null ? "" : label;
        LabelAggregate agg = labels.get(key);
        if (agg == null) {
            if (labels.size() >= maxLabels && !OTHER_LABELS.equals(key)) {
                agg = labels.computeIfAbsent(OTHER_LABELS, k -> new LabelAggregate(maxCells));
            } else {
                agg = new LabelAggregate(maxCells);
                labels.put(key, agg);
            }
        }
        agg.add(startMs, elapsedMs, success);
        overall.add(startMs, elapsedMs, success);
        if (!success && failureMessage != null && !failureMessage.isBlank()) {
            if (failureReasons.containsKey(failureMessage) || failureReasons.size() < maxFailureReasons) {
                failureReasons.merge(failureMessage, 1L, Long::sum);
            } else {
                failureReasons.merge(OTHER_FAILURES, 1L, Long::sum);
            }
        }
    }

    /** Labels in first-seen order (without {@link #OVERALL}). */
    public synchronized List<String> labelNames() {
        return new ArrayList<>(labels.keySet());
    }

    public synchronized boolean hasLabel(String label) {
        return OVERALL.equals(label) ? overall.count > 0 : labels.containsKey(label);
    }

    public synchronized long totalSamples() {
        return overall.count;
    }

    public synchronized Map<String, Long> failureReasons() {
        return new LinkedHashMap<>(failureReasons);
    }

    /** Largest number of time cells held by any label. */
    public synchronized int maxCellsInUse() {
        int max = overall.series.size();
        for (LabelAggregate a : labels.values()) {
            max = Math.max(max, a.series.size());
        }
        return max;
    }

    /** Approximate retained bytes of all aggregates (for diagnostics). */
    public synchronized long retainedBytes() {
        long bytes = overall.hist.retainedBytes() + overall.series.retainedBytes();
        for (LabelAggregate a : labels.values()) {
            bytes += 64 + a.hist.retainedBytes() + a.series.retainedBytes();
        }
        return bytes;
    }

    /**
     * Run timeline with Reveal's warmup rule: the steady state starts at the first 5 s bucket whose
     * throughput reaches 80 % of the peak bucket (never before the first request), capped at half the
     * run; without such a bucket it starts after the first 10 % of the run.
     */
    public synchronized RunWindow window() {
        if (overall.count == 0) {
            return RunWindow.EMPTY;
        }
        long start = overall.minStart;
        long end = overall.maxEnd;
        long duration = end - start;
        long fallback = start + (long) (duration * 0.10);
        CellSeries.ResampledCounts rs = overall.series.resample(5);
        double eff = rs.widthS();
        double peak = 0;
        for (long[] b : rs.buckets()) {
            peak = Math.max(peak, b[1] / eff);
        }
        double threshold = peak * 0.8;
        long maxWarmup = start + (long) (duration * 0.5);
        long warmupEnd = fallback;
        for (long[] b : rs.buckets()) {
            if (b[1] / eff >= threshold) {
                warmupEnd = Math.max(start, Math.min(b[0], maxWarmup));
                break;
            }
        }
        return new RunWindow(start, warmupEnd, end);
    }

    /** Aggregates for {@code label} ({@link #OVERALL} for the whole run) over {@code window}. */
    public synchronized WindowStats stats(String label, SloWindow window) {
        LabelAggregate a = OVERALL.equals(label) ? overall : labels.get(label);
        if (a == null || a.count == 0) {
            return WindowStats.empty(window);
        }
        RunWindow run = window();
        double mean = (double) a.sumElapsed / a.count;
        WindowStats full = new WindowStats(window, a.count, a.errors, run.durationMs(), true, a.hist, null, mean);
        if (window == SloWindow.FULL) {
            return full;
        }
        long half = a.series.widthMs() / 2;
        long n = 0;
        long err = 0;
        boolean wholeRun = true;
        DdSketch merged = new DdSketch();
        for (Object[] e : a.series.nonEmpty()) {
            long cellStart = (long) e[0];
            CellSeries.Cell c = (CellSeries.Cell) e[1];
            if (cellStart + half >= run.steadyStartMs() && cellStart <= run.endMs()) {
                n += c.n;
                err += c.err;
                merged.merge(c.sketch);
            } else {
                wholeRun = false;
            }
        }
        long steadyDuration = Math.max(0, run.endMs() - run.steadyStartMs());
        if (wholeRun) {
            // Every sample of this label is in steady state: exact figures, over the steady-state duration.
            return new WindowStats(window, a.count, a.errors, steadyDuration, true, a.hist, null, mean);
        }
        return new WindowStats(window, n, err, steadyDuration, false, null, merged, Double.NaN);
    }
}
