package com.perfsage.jmeter.stats;

import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloWindow;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StreamingAggregatorTest {

    private static final long T0 = 1_700_000_000_000L;

    @Test
    void warmupEndsAtFirstBucketReachingEightyPercentOfPeakLikeReveal() {
        StreamingAggregator agg = new StreamingAggregator();
        agg.add("a", T0 + 1_000, 10, true, null);
        for (int i = 0; i < 2; i++) {
            agg.add("a", T0 + 5_000 + i * 100L, 10, true, null);
        }
        for (int i = 0; i < 40; i++) {
            agg.add("a", T0 + 10_000 + i * 250L, 10, true, null);
        }
        RunWindow w = agg.window();
        assertEquals(T0 + 10_000 - (T0 + 10_000) % 5_000, w.steadyStartMs());
        assertEquals(T0 + 1_000, w.startMs());
        assertEquals(T0 + 10_000 + 39 * 250 + 10, w.endMs());
    }

    @Test
    void theRunEndsWhenTheLastRequestFinishes() {
        StreamingAggregator agg = new StreamingAggregator();
        agg.add("slow", T0, 60_000, true, null);
        for (int i = 1; i <= 100; i++) {
            agg.add("a", T0 + i * 1_000L, 10, true, null);
        }
        RunWindow w = agg.window();
        assertEquals(T0 + 100_010, w.endMs());
        WindowStats full = agg.stats(StreamingAggregator.OVERALL, SloWindow.FULL);
        assertEquals(101.0 / 100.01, full.throughputRps(), 1e-9);
    }

    @Test
    void fullWindowReportsExactMinAndMax() {
        StreamingAggregator agg = new StreamingAggregator();
        agg.add("a", T0, 7, true, null);
        agg.add("a", T0 + 1, 70_000, true, null);
        agg.add("a", T0 + 2, 3, false, "boom");
        WindowStats full = agg.stats("a", SloWindow.FULL);
        assertEquals(3.0, full.minMs());
        assertEquals(70_000.0, full.maxMs());
        assertTrue(Double.isNaN(WindowStats.empty(SloWindow.FULL).minMs()));
    }

    @Test
    void steadyStateThroughputOfALabelWithoutWarmupSamplesUsesTheSteadyDuration() {
        StreamingAggregator agg = new StreamingAggregator();
        for (int i = 0; i < 20; i++) {
            agg.add("warm", T0 + i * 1_000L, 10, true, null);
        }
        for (int i = 0; i < 400; i++) {
            agg.add("late", T0 + 20_000 + i * 100L, 10, true, null);
        }
        RunWindow w = agg.window();
        assertTrue(w.steadyStartMs() >= T0 + 20_000, w.toString());
        WindowStats late = agg.stats("late", SloWindow.STEADY_STATE);
        assertEquals(400, late.count());
        assertTrue(late.exactPercentiles(), "a label with no warmup samples keeps exact percentiles");
        assertEquals(400 / ((w.endMs() - w.steadyStartMs()) / 1000.0), late.throughputRps(), 1e-9);
    }

    @Test
    void steadyStateNeverStartsBeforeTheFirstRequest() {
        StreamingAggregator agg = new StreamingAggregator();
        // The first 5 s bucket is 90 % full, so it qualifies as steady state although it starts before the run.
        for (int i = 0; i < 600; i++) {
            agg.add("flat", T0 + 500 + i * 100L, 10, true, null);
        }
        RunWindow w = agg.window();
        assertEquals(T0 + 500, w.startMs());
        assertEquals(w.startMs(), w.steadyStartMs(), "flat load has no warmup");
        WindowStats ss = agg.stats("flat", SloWindow.STEADY_STATE);
        assertEquals(agg.stats("flat", SloWindow.FULL).throughputRps(), ss.throughputRps(), 1e-9);
    }

    @Test
    void warmupIsCappedAtHalfTheDuration() {
        StreamingAggregator agg = new StreamingAggregator();
        for (int i = 0; i < 10; i++) {
            agg.add("a", T0 + i * 1_000L, 1, true, null);
        }
        for (int i = 0; i < 100; i++) {
            agg.add("a", T0 + 95_000 + i * 40L, 1, true, null);
        }
        RunWindow w = agg.window();
        assertTrue(w.steadyStartMs() <= w.startMs() + (w.endMs() - w.startMs()) / 2, w.toString());
    }

    @Test
    void steadyStateExcludesWarmupSamples() {
        StreamingAggregator agg = new StreamingAggregator();
        // 20 s of slow warmup at 1 req/s, then 60 s of fast steady load at 20 req/s.
        for (int i = 0; i < 20; i++) {
            agg.add("api", T0 + i * 1_000L, 5_000, true, null);
        }
        for (int i = 0; i < 1_200; i++) {
            agg.add("api", T0 + 20_000 + i * 50L, 50, i % 100 != 0, "boom");
        }
        WindowStats steady = agg.stats("api", SloWindow.STEADY_STATE);
        WindowStats full = agg.stats("api", SloWindow.FULL);
        assertFalse(steady.wholeRun());
        assertEquals(1_200, steady.count());
        assertEquals(12, steady.errors());
        assertEquals(1_220, full.count());
        assertEquals(50.0, steady.percentile(99, PercentileMethod.NEAREST_RANK), 0.0);
        assertEquals(5_000.0, full.percentile(99, PercentileMethod.NEAREST_RANK), 0.0);
        assertEquals(1.0, steady.errorRatePct(), 1e-9);
    }

    @Test
    void steadyStateUsesExactFiguresWhenTheWindowCoversTheWholeRun() {
        StreamingAggregator agg = new StreamingAggregator();
        for (int i = 0; i < 1_000; i++) {
            agg.add("flat", T0 + i * 10L, 100 + (i % 37), true, null);
        }
        WindowStats steady = agg.stats("flat", SloWindow.STEADY_STATE);
        assertTrue(steady.wholeRun());
        WindowStats full = agg.stats("flat", SloWindow.FULL);
        assertEquals(full.percentile(95, PercentileMethod.NEAREST_RANK),
                steady.percentile(95, PercentileMethod.NEAREST_RANK), 0.0);
    }

    @Test
    void labelCountIsCappedAndOverflowGoesToOtherLabels() {
        StreamingAggregator agg = new StreamingAggregator(3, 128, 10);
        for (int i = 0; i < 10; i++) {
            agg.add("label-" + i, T0 + i, 10, true, null);
        }
        assertEquals(4, agg.labelNames().size());
        assertTrue(agg.labelNames().contains(StreamingAggregator.OTHER_LABELS));
        assertEquals(7, agg.stats(StreamingAggregator.OTHER_LABELS, SloWindow.FULL).count());
        assertEquals(10, agg.stats(StreamingAggregator.OVERALL, SloWindow.FULL).count());
    }

    @Test
    void failureReasonsAreCappedWithOverflowCounted() {
        StreamingAggregator agg = new StreamingAggregator(100, 128, 2);
        agg.add("a", T0, 1, false, "m1");
        agg.add("a", T0, 1, false, "m2");
        agg.add("a", T0, 1, false, "m3");
        agg.add("a", T0, 1, false, "m1");
        assertEquals(2L, agg.failureReasons().get("m1"));
        assertEquals(1L, agg.failureReasons().get(StreamingAggregator.OTHER_FAILURES));
    }

    @Test
    void timeSeriesCellsStayBoundedOverAMultiDayRun() {
        StreamingAggregator agg = new StreamingAggregator();
        Random rnd = new Random(3);
        long threeDays = 3L * 24 * 3600 * 1000;
        for (long t = 0; t < threeDays; t += 5_000) {
            agg.add("api", T0 + t, 50 + rnd.nextInt(50), true, null);
        }
        assertTrue(agg.maxCellsInUse() <= StreamingAggregator.DEFAULT_MAX_CELLS,
                "cells in use: " + agg.maxCellsInUse());
    }
}
