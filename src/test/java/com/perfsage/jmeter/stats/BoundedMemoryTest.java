package com.perfsage.jmeter.stats;

import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloWindow;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves the aggregation core keeps memory bounded: retained heap after one million samples and
 * after ten million samples (a simulated 10-hour run over 20 labels) differ by less than 4 MB.
 * Holding every sample, as SLO Reporter 0.1 did, would need several hundred megabytes for this.
 */
class BoundedMemoryTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final int LABELS = 20;
    private static final long TOTAL = 10_000_000L;
    private static final long TEN_HOURS_MS = 10L * 3600 * 1000;

    private static long usedHeapAfterGc() throws InterruptedException {
        Runtime rt = Runtime.getRuntime();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            System.gc();
            Thread.sleep(50);
            best = Math.min(best, rt.totalMemory() - rt.freeMemory());
        }
        return best;
    }

    @Test
    void retainedHeapDoesNotGrowWithSampleCount() throws InterruptedException {
        StreamingAggregator agg = new StreamingAggregator();
        String[] labels = new String[LABELS];
        for (int i = 0; i < LABELS; i++) {
            labels[i] = "GET /api/resource-" + i;
        }
        Random rnd = new Random(42);
        long step = TEN_HOURS_MS / TOTAL;
        long afterOneMillion = 0;
        for (long i = 0; i < TOTAL; i++) {
            long elapsed = (long) Math.min(60_000, Math.exp(4.5 + 0.9 * rnd.nextGaussian()));
            agg.add(labels[(int) (i % LABELS)], T0 + i * Math.max(1, step), elapsed, rnd.nextInt(1000) != 0, "HTTP 500");
            if (i == 1_000_000L) {
                afterOneMillion = usedHeapAfterGc();
            }
        }
        long afterTenMillion = usedHeapAfterGc();
        long growth = afterTenMillion - afterOneMillion;
        System.out.printf("[BoundedMemoryTest] retained heap after 1M samples: %.1f MB, after 10M: %.1f MB, growth: %.2f MB, cells in use: %d%n",
                afterOneMillion / 1e6, afterTenMillion / 1e6, growth / 1e6, agg.maxCellsInUse());

        assertEquals(TOTAL, agg.stats(StreamingAggregator.OVERALL, SloWindow.FULL).count());
        assertTrue(agg.stats(StreamingAggregator.OVERALL, SloWindow.STEADY_STATE)
                .percentile(99, PercentileMethod.NEAREST_RANK) > 0);
        assertTrue(growth < 4_000_000L, "retained heap grew by " + growth + " bytes between 1M and 10M samples");
    }
}
