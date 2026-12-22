package com.perfsage.jmeter.stats;

/**
 * Whole-run latency histogram: one counter per integer millisecond below {@link #EXACT_LIMIT}
 * (65.536 s), and Reveal's 0.5 % sketch above it.
 * <p>
 * Below the limit every percentile method is exact, because JMeter reports elapsed time in whole
 * milliseconds. Counters are allocated in pages of 256 only for the latency ranges that occur, so
 * memory is at most 512 KB per label (typically 10–40 KB) whatever the number of samples.
 */
public final class ExactHistogram {

    public static final int EXACT_LIMIT = 1 << 16;
    private static final int PAGE_BITS = 8;
    private static final int PAGE_SIZE = 1 << PAGE_BITS;
    private static final int PAGES = EXACT_LIMIT >> PAGE_BITS;

    private final long[][] pages = new long[PAGES][];
    private final long[] pageTotals = new long[PAGES];
    private final DdSketch overflow = new DdSketch();
    private long exactCount;
    private long count;
    private long min = Long.MAX_VALUE;
    private long max = Long.MIN_VALUE;

    /** Adds one elapsed time; negative values count as 0, as in Reveal. */
    public void add(long elapsedMs) {
        long v = Math.max(0, elapsedMs);
        count++;
        min = Math.min(min, v);
        max = Math.max(max, v);
        if (v < EXACT_LIMIT) {
            int page = (int) (v >>> PAGE_BITS);
            long[] counts = pages[page];
            if (counts == null) {
                counts = new long[PAGE_SIZE];
                pages[page] = counts;
            }
            counts[(int) (v & (PAGE_SIZE - 1))]++;
            pageTotals[page]++;
            exactCount++;
        } else {
            overflow.add(v);
        }
    }

    public long count() {
        return count;
    }

    /** Smallest value, or 0 when empty. */
    public long min() {
        return count == 0 ? 0 : min;
    }

    /** Largest value, or 0 when empty. */
    public long max() {
        return count == 0 ? 0 : max;
    }

    /** Exact value at 0-based rank {@code r} below the limit; sketch value above it. */
    private double valueAtRank(long r, boolean revealBins) {
        if (r >= exactCount) {
            return overflow.valueAtRank(r - exactCount, false);
        }
        long seen = 0;
        for (int p = 0; p < PAGES; p++) {
            if (seen + pageTotals[p] <= r) {
                seen += pageTotals[p];
                continue;
            }
            long[] counts = pages[p];
            for (int i = 0; i < PAGE_SIZE; i++) {
                seen += counts[i];
                if (r < seen) {
                    long v = ((long) p << PAGE_BITS) + i;
                    if (!revealBins) {
                        return v;
                    }
                    return v == 0 ? 0.0 : DdSketch.binValue(DdSketch.binOf(v));
                }
            }
        }
        throw new IllegalStateException("Rank " + r + " not found in a histogram of " + exactCount + " exact values");
    }

    private double interpolate(double q, boolean revealBins) {
        if (count == 0) {
            return Double.NaN;
        }
        double h = (count - 1) * Math.max(0.0, Math.min(1.0, q));
        long lo = (long) Math.floor(h);
        long hi = (long) Math.ceil(h);
        double a = valueAtRank(lo, revealBins);
        if (lo == hi) {
            return a;
        }
        double b = valueAtRank(hi, revealBins);
        return a + (h - lo) * (b - a);
    }

    /** {@code nearest-rank}: the value at 1-based rank {@code ceil(p/100 * n)}; NaN when empty. */
    public double nearestRank(double p) {
        if (count == 0) {
            return Double.NaN;
        }
        return valueAtRank(DdSketch.nearestRankIndex(p, count), false);
    }

    /** {@code linear}: interpolation between closest ranks ({@code PERCENTILE_CONT}); NaN when empty. */
    public double linear(double p) {
        return interpolate(p / 100.0, false);
    }

    /** {@code ddsketch}: exactly what Reveal's sketch reports for the same values; NaN when empty. */
    public double ddsketch(double p) {
        return interpolate(p / 100.0, true);
    }

    /** Exact count of values {@code <= v} below the limit; sketch accuracy above it. */
    public long countLe(double v) {
        if (v < 0) {
            return 0;
        }
        if (v >= EXACT_LIMIT) {
            return exactCount + overflow.countLe(v);
        }
        long limit = (long) Math.floor(v);
        int lastPage = (int) (limit >>> PAGE_BITS);
        long n = 0;
        for (int p = 0; p < lastPage; p++) {
            n += pageTotals[p];
        }
        long[] counts = pages[lastPage];
        if (counts != null) {
            int upto = (int) (limit & (PAGE_SIZE - 1));
            for (int i = 0; i <= upto; i++) {
                n += counts[i];
            }
        }
        return n;
    }

    /** Approximate retained size in bytes. */
    long retainedBytes() {
        long bytes = 16L + 16L + 8L * PAGES * 2 + overflow.retainedBytes();
        for (long[] page : pages) {
            if (page != null) {
                bytes += 16L + 8L * PAGE_SIZE;
            }
        }
        return bytes;
    }
}
