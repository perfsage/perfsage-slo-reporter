package com.perfsage.jmeter.stats;

import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloWindow;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measures percentile accuracy against a sort of every sample over about 1.8 million samples: a
 * 10-minute run with a 60-second warmup at a fifth of the steady rate and a slow tail above the
 * 65.5 s exact limit. The figures printed here are the ones quoted in {@code docs/percentiles.md}.
 */
class PercentileAccuracyTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final int RUN_MS = 600_000;
    private static final int WARMUP_MS = 60_000;
    private static final long CELL_MS = 5_000;
    private static final double[] PERCENTILES = {50, 90, 95, 99, 99.9, 99.99, 100};

    @Test
    void fullWindowIsExactBelowTheLimitAndSteadyStateStaysWithinHalfAPercent() {
        Random rnd = new Random(2027);
        long[] starts = new long[2_100_000];
        long[] elapsed = new long[starts.length];
        int n = 0;
        StreamingAggregator agg = new StreamingAggregator();
        for (int ms = 0; ms < RUN_MS; ms++) {
            int k = ms < WARMUP_MS ? (rnd.nextInt(5) == 0 ? 1 : 0) : 3 + (rnd.nextInt(3) == 0 ? 1 : 0);
            for (int j = 0; j < k; j++) {
                long e = rnd.nextInt(10_000) == 0
                        ? 70_000 + rnd.nextInt(50_000)
                        : (long) Math.min(60_000, Math.exp(5 + rnd.nextGaussian()));
                starts[n] = T0 + ms;
                elapsed[n] = e;
                agg.add("GET /api/items", T0 + ms, e, true, null);
                n++;
            }
        }
        RunWindow run = agg.window();
        assertEquals(T0 + WARMUP_MS, run.steadyStartMs(), "warmup should end with the low-rate phase");
        assertEquals(RUN_MS / CELL_MS, agg.maxCellsInUse(), "a 10-minute run keeps 5 s cells");

        long[] all = Arrays.copyOf(elapsed, n);
        Arrays.sort(all);
        long[] steady = new long[n];
        int m = 0;
        for (int i = 0; i < n; i++) {
            long cellStart = Math.floorDiv(starts[i], CELL_MS) * CELL_MS;
            if (cellStart + CELL_MS / 2 >= run.steadyStartMs()) {
                steady[m++] = elapsed[i];
            }
        }
        steady = Arrays.copyOf(steady, m);
        Arrays.sort(steady);

        WindowStats full = agg.stats("GET /api/items", SloWindow.FULL);
        WindowStats ss = agg.stats("GET /api/items", SloWindow.STEADY_STATE);
        assertEquals(n, full.count());
        assertEquals(m, ss.count());
        assertTrue(full.exactPercentiles());
        assertTrue(!ss.exactPercentiles());

        double worstFullTail = 0;
        double worstSteady = 0;
        for (double p : PERCENTILES) {
            long nr = nearestRank(all, p);
            double lin = linear(all, p);
            double gotNr = full.percentile(p, PercentileMethod.NEAREST_RANK);
            double gotLin = full.percentile(p, PercentileMethod.LINEAR);
            if (nr < ExactHistogram.EXACT_LIMIT) {
                assertEquals(nr, gotNr, 0.0, "full nearest-rank p" + p);
            } else {
                worstFullTail = Math.max(worstFullTail, rel(gotNr, nr));
            }
            if (lin < ExactHistogram.EXACT_LIMIT - 1) {
                assertEquals(lin, gotLin, 1e-9, "full linear p" + p);
            } else {
                worstFullTail = Math.max(worstFullTail, rel(gotLin, lin));
            }
            worstSteady = Math.max(worstSteady, rel(ss.percentile(p, PercentileMethod.NEAREST_RANK), nearestRank(steady, p)));
            worstSteady = Math.max(worstSteady, rel(ss.percentile(p, PercentileMethod.LINEAR), linear(steady, p)));
        }
        System.out.printf("[PercentileAccuracyTest] samples: %d (steady state %d); worst relative error: full window "
                + "above 65.5 s %.4f %%, steady state %.4f %%%n", n, m, worstFullTail * 100, worstSteady * 100);
        assertTrue(worstFullTail <= 0.005, "full-window tail error " + worstFullTail);
        assertTrue(worstSteady <= 0.005, "steady-state error " + worstSteady);
    }

    private static long nearestRank(long[] sorted, double p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        return sorted[Math.max(1, Math.min(rank, sorted.length)) - 1];
    }

    private static double linear(long[] sorted, double p) {
        return DdSketchTest.exactLinear(sorted, p / 100.0);
    }

    private static double rel(double got, double want) {
        return Math.abs(got - want) / Math.max(want, 1.0);
    }
}
