package com.perfsage.jmeter.stats;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DdSketchTest {

    /** Same generator as Reveal's sketch tests, so both suites exercise the same population. */
    static long[] lcg(int n) {
        long x = 12345L;
        long[] out = new long[n];
        for (int i = 0; i < n; i++) {
            x = x * 6364136223846793005L + 1442695040888963407L;
            double u = (double) (x >>> 33) / (double) (1L << 31);
            out[i] = Math.round(5.0 * (1.0 + 20000.0 * u * u * u));
        }
        return out;
    }

    static double exactLinear(long[] sorted, double q) {
        double h = (sorted.length - 1) * q;
        int lo = (int) Math.floor(h);
        int hi = (int) Math.ceil(h);
        return sorted[lo] + (h - lo) * (sorted[hi] - sorted[lo]);
    }

    @Test
    void relativeErrorIsWithinHalfAPercentLikeReveal() {
        long[] data = lcg(100_000);
        DdSketch s = new DdSketch();
        for (long v : data) {
            s.add(v);
        }
        Arrays.sort(data);
        for (double q : new double[]{0.0, 0.01, 0.25, 0.5, 0.9, 0.95, 0.99, 0.999, 1.0}) {
            double want = exactLinear(data, q);
            double got = s.quantile(q);
            assertTrue(Math.abs(got - want) / Math.max(want, 1.0) <= 0.0051,
                    "q=" + q + ": got " + got + ", want " + want);
        }
    }

    @Test
    void smallPopulationsInterpolateLikePercentileCont() {
        DdSketch s = new DdSketch();
        s.add(10);
        s.add(100);
        s.add(1000);
        double got = s.quantile(0.95);
        double want = 100.0 + 0.9 * 900.0;
        assertTrue(Math.abs(got - want) / want < 0.006, got + " vs " + want);
    }

    @Test
    void mergeEqualsSinglePassAndZeroBucketWorks() {
        long[] data = lcg(10_000);
        DdSketch a = new DdSketch();
        DdSketch b = new DdSketch();
        DdSketch all = new DdSketch();
        for (int i = 0; i < data.length; i++) {
            (i < 3_333 ? a : b).add(data[i]);
            all.add(data[i]);
        }
        b.add(0);
        all.add(0);
        a.merge(b);
        assertEquals(all.total(), a.total());
        for (double q : new double[]{0.0, 0.5, 0.99, 1.0}) {
            assertEquals(all.quantile(q), a.quantile(q), 0.0);
        }
        assertEquals(0.0, a.quantile(0.0), 0.0);
        assertTrue(Double.isNaN(new DdSketch().quantile(0.5)));
    }

    @Test
    void countsBeyondTwoBillionDoNotOverflow() {
        DdSketch a = new DdSketch();
        a.add(5);
        a.add(9);
        for (int i = 0; i < 32; i++) {
            DdSketch copy = new DdSketch();
            copy.merge(a);
            a.merge(copy);
        }
        assertEquals(2L << 32, a.total());
        assertEquals(9.0, a.nearestRank(100), 0.05);
        assertEquals(5.0, a.nearestRank(50), 0.03);
    }

    @Test
    void handlesValuesBeyondLookupTable() {
        DdSketch s = new DdSketch();
        s.add(5_000_000);
        double v = s.quantile(0.5);
        assertTrue(Math.abs(v - 5e6) / 5e6 < 0.0051, String.valueOf(v));
    }

    @Test
    void binBoundariesMatchRevealDefinition() {
        // Bucket k covers (gamma^(k-1), gamma^k]; values 1..~100 each get their own bucket.
        for (long v = 1; v < 100; v++) {
            assertTrue(DdSketch.binOf(v) < DdSketch.binOf(v + 1), "v=" + v);
        }
        assertEquals(DdSketch.binOf(70_000), (int) Math.ceil(Math.log(70_000) / Math.log(DdSketch.GAMMA)));
    }

    @Test
    void nearestRankSnapsToTheIntegerWhenABucketHoldsOnlyOneValue() {
        DdSketch s = new DdSketch();
        for (long v = 1; v <= 100; v++) {
            s.add(v);
        }
        assertEquals(95.0, s.nearestRank(95.0), 0.0);
        assertEquals(1.0, s.nearestRank(0.5), 0.0);
        assertEquals(50.5, s.linear(50.0), 0.0);
    }

    @Test
    void countLeIsExactUpToTheBucketHoldingTheValue() {
        DdSketch s = new DdSketch();
        for (long v : new long[]{0, 10, 20, 500, 501, 4000}) {
            s.add(v);
        }
        assertEquals(1, s.countLe(0));
        assertEquals(3, s.countLe(20));
        assertEquals(5, s.countLe(501));
        assertEquals(6, s.countLe(1e9));
    }
}
