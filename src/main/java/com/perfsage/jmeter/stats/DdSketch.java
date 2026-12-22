package com.perfsage.jmeter.stats;

import java.util.Arrays;

/**
 * Log-linear quantile sketch with 0.5 % relative accuracy, bucket-for-bucket identical to Reveal's
 * {@code reveal-engine/src/rollup/sketch.rs}.
 * <p>
 * Values are non-negative integers (milliseconds). Bucket {@code k} covers {@code (γ^(k-1), γ^k]} with
 * {@code γ = (1 + α) / (1 - α)}, {@code α = 0.005}; zero has its own bucket. Memory grows with the
 * spread of the values (about 100 buckets per factor of ten), never with the number of values.
 */
public final class DdSketch {

    public static final double ALPHA = 0.005;
    static final double GAMMA = (1.0 + ALPHA) / (1.0 - ALPHA);
    private static final double INV_LN_GAMMA = 1.0 / Math.log(GAMMA);
    private static final int TABLE_LEN = 1 << 16;
    /** Returned by {@link #binOf(long)} for zero (and negative) values. */
    static final int ZERO_BIN = Integer.MIN_VALUE;

    private static final class Table {
        static final short[] BINS = build();

        private static short[] build() {
            short[] t = new short[TABLE_LEN];
            for (int v = 1; v < TABLE_LEN; v++) {
                t[v] = (short) Math.ceil(Math.log(v) * INV_LN_GAMMA);
            }
            return t;
        }
    }

    private int off;
    private long zero;
    private int[] bins = new int[0];
    private int used;

    /** Bucket index of a value, or {@link #ZERO_BIN} for values {@code <= 0}. */
    static int binOf(long v) {
        if (v <= 0) {
            return ZERO_BIN;
        }
        if (v < TABLE_LEN) {
            return Table.BINS[(int) v];
        }
        return (int) Math.ceil(Math.log(v) * INV_LN_GAMMA);
    }

    /** Representative value of a bucket (minimises the relative error), as in Reveal. */
    static double binValue(int k) {
        return 2.0 * Math.pow(GAMMA, k) / (GAMMA + 1.0);
    }

    /**
     * The single integer a bucket can hold, when it holds exactly one (true for every value below
     * about 100 ms); otherwise the representative value.
     */
    static double snappedBinValue(int k) {
        double rep = binValue(k);
        if (rep < 1_000) {
            long c = Math.round(rep);
            if (binOf(c) == k && binOf(c - 1) != k && binOf(c + 1) != k) {
                return c;
            }
        }
        return rep;
    }

    public void add(long v) {
        addBin(binOf(v), 1);
    }

    void addBin(int k, long count) {
        if (k == ZERO_BIN) {
            zero += count;
            return;
        }
        if (used == 0) {
            off = k;
            ensureCapacity(1);
            used = 1;
            bins[0] = Math.toIntExact(count);
            return;
        }
        if (k < off) {
            int grow = off - k;
            int[] next = new int[Math.max(used + grow, bins.length)];
            System.arraycopy(bins, 0, next, grow, used);
            bins = next;
            used += grow;
            off = k;
        }
        int idx = k - off;
        if (idx >= used) {
            ensureCapacity(idx + 1);
            used = idx + 1;
        }
        bins[idx] = Math.addExact(bins[idx], Math.toIntExact(count));
    }

    private void ensureCapacity(int need) {
        if (bins.length < need) {
            bins = Arrays.copyOf(bins, Math.max(need, Math.min(bins.length * 2 + 8, need + 64)));
        }
    }

    public void merge(DdSketch o) {
        zero += o.zero;
        for (int i = 0; i < o.used; i++) {
            if (o.bins[i] != 0) {
                addBin(o.off + i, o.bins[i]);
            }
        }
    }

    public long total() {
        long n = zero;
        for (int i = 0; i < used; i++) {
            n += bins[i];
        }
        return n;
    }

    public boolean isEmpty() {
        return total() == 0;
    }

    /** Bucket holding the value at 0-based rank {@code r}, or {@link #ZERO_BIN}. */
    private int binAtRank(long r) {
        long seen = zero;
        if (r < seen) {
            return ZERO_BIN;
        }
        for (int i = 0; i < used; i++) {
            seen += bins[i];
            if (r < seen) {
                return off + i;
            }
        }
        return off + used - 1;
    }

    double valueAtRank(long r, boolean snap) {
        int k = binAtRank(r);
        if (k == ZERO_BIN) {
            return 0.0;
        }
        return snap ? snappedBinValue(k) : binValue(k);
    }

    /** Reveal's continuous quantile ({@code q} in 0..1); NaN when empty. */
    public double quantile(double q) {
        return interpolate(q, false);
    }

    private double interpolate(double q, boolean snap) {
        long n = total();
        if (n == 0) {
            return Double.NaN;
        }
        double h = (n - 1) * Math.max(0.0, Math.min(1.0, q));
        long lo = (long) Math.floor(h);
        long hi = (long) Math.ceil(h);
        double a = valueAtRank(lo, snap);
        if (lo == hi) {
            return a;
        }
        double b = valueAtRank(hi, snap);
        return a + (h - lo) * (b - a);
    }

    /** {@code ddsketch} method: Reveal's estimate for percentile {@code p} (0..100). */
    public double ddsketch(double p) {
        return quantile(p / 100.0);
    }

    /** {@code nearest-rank} method on the sketch: exact rank, value within 0.5 %. */
    public double nearestRank(double p) {
        long n = total();
        if (n == 0) {
            return Double.NaN;
        }
        return valueAtRank(nearestRankIndex(p, n), true);
    }

    /** {@code linear} method on the sketch: exact ranks, values within 0.5 %. */
    public double linear(double p) {
        return interpolate(p / 100.0, true);
    }

    static long nearestRankIndex(double p, long n) {
        long rank = (long) Math.ceil(p / 100.0 * n);
        return Math.max(1, Math.min(rank, n)) - 1;
    }

    /** Count of values {@code <= v}, exact up to the bucket containing {@code v}. */
    public long countLe(double v) {
        if (v < 0) {
            return 0;
        }
        int k = binOf((long) Math.floor(v));
        if (k == ZERO_BIN) {
            return zero;
        }
        long n = zero;
        int upto = Math.max(0, Math.min(k - off + 1, used));
        for (int i = 0; i < upto; i++) {
            n += bins[i];
        }
        return n;
    }

    /** Approximate retained size in bytes. */
    long retainedBytes() {
        return 32L + 16L + 4L * bins.length;
    }
}
