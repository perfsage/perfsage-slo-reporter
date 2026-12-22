package com.perfsage.jmeter.stats;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExactHistogramTest {

    private static long exactNearestRank(long[] sorted, double p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        rank = Math.max(1, Math.min(rank, sorted.length));
        return sorted[rank - 1];
    }

    @Test
    void nearestRankAndLinearAreExactBelowTheExactLimit() {
        Random rnd = new Random(7);
        long[] data = new long[200_000];
        ExactHistogram h = new ExactHistogram();
        for (int i = 0; i < data.length; i++) {
            data[i] = (long) Math.min(ExactHistogram.EXACT_LIMIT - 1, Math.exp(3 + 2 * rnd.nextGaussian()));
            h.add(data[i]);
        }
        Arrays.sort(data);
        for (double p : new double[]{0.1, 1, 25, 50, 90, 95, 99, 99.9, 100}) {
            assertEquals(exactNearestRank(data, p), h.nearestRank(p), 0.0, "p" + p);
            assertEquals(DdSketchTest.exactLinear(data, p / 100.0), h.linear(p), 1e-9, "p" + p);
        }
        assertEquals(data.length, h.count());
        assertEquals(data[0], h.min());
        assertEquals(data[data.length - 1], h.max());
    }

    @Test
    void ddsketchMethodReproducesRevealSketchExactly() {
        long[] data = DdSketchTest.lcg(50_000);
        ExactHistogram h = new ExactHistogram();
        DdSketch s = new DdSketch();
        for (long v : data) {
            h.add(v);
            s.add(v);
        }
        h.add(250_000);
        s.add(250_000);
        h.add(0);
        s.add(0);
        for (double p : new double[]{0, 10, 50, 90, 95, 99, 99.99, 100}) {
            assertEquals(s.quantile(p / 100.0), h.ddsketch(p), 0.0, "p" + p);
        }
    }

    @Test
    void valuesAboveTheExactLimitKeepHalfAPercentAccuracy() {
        ExactHistogram h = new ExactHistogram();
        h.add(10);
        h.add(120_000);
        double v = h.nearestRank(100);
        assertTrue(Math.abs(v - 120_000) / 120_000 <= 0.005, String.valueOf(v));
        assertEquals(120_000, h.max());
    }

    @Test
    void countLeIsExact() {
        ExactHistogram h = new ExactHistogram();
        for (long v : new long[]{0, 1, 499, 500, 501, 2000}) {
            h.add(v);
        }
        assertEquals(4, h.countLe(500));
        assertEquals(5, h.countLe(1999.5));
        assertEquals(1, h.countLe(0));
    }

    @Test
    void emptyHistogramReturnsNaN() {
        ExactHistogram h = new ExactHistogram();
        assertTrue(Double.isNaN(h.nearestRank(99)));
        assertTrue(Double.isNaN(h.linear(99)));
        assertTrue(Double.isNaN(h.ddsketch(99)));
    }
}
