package com.perfsage.jmeter.slo;

import com.perfsage.jmeter.SLOAnalysisResult;
import com.perfsage.jmeter.stats.StreamingAggregator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SloEvaluatorTest {

    private static final long T0 = 1_700_000_000_000L;

    private static StreamingAggregator hundredSamples() {
        StreamingAggregator agg = new StreamingAggregator();
        // Elapsed 1..100 ms, one per 100 ms, 2 failures.
        for (int i = 1; i <= 100; i++) {
            agg.add("GET /a", T0 + i * 100L, i, i != 50 && i != 60, "HTTP 500");
        }
        return agg;
    }

    private static SloDefinition def(String id, String label, SloMetric metric, double percentile, double threshold,
                                     Comparison cmp, PercentileMethod method, SloWindow window) {
        return new SloDefinition(id, label, metric, percentile, threshold, cmp, method, window, false, null, "perfsage.yaml");
    }

    @Test
    void evaluatesPercentileErrorRateThroughputAndApdex() {
        StreamingAggregator agg = hundredSamples();
        List<SLOAnalysisResult.SLOEvaluation> evs = SloEvaluator.evaluate(List.of(
                def("p95", "GET /a", SloMetric.LATENCY_PERCENTILE, 95, 95, Comparison.LTE, PercentileMethod.NEAREST_RANK, SloWindow.FULL),
                def("p95-tight", "*", SloMetric.LATENCY_PERCENTILE, 95, 94, Comparison.LTE, PercentileMethod.NEAREST_RANK, SloWindow.FULL),
                def("p50-linear", "*", SloMetric.LATENCY_PERCENTILE, 50, 50.5, Comparison.LTE, PercentileMethod.LINEAR, SloWindow.FULL),
                def("errors", "*", SloMetric.ERROR_RATE_PCT, 0, 2, Comparison.LTE, null, SloWindow.FULL),
                def("tps", "*", SloMetric.THROUGHPUT_RPS, 0, 10, Comparison.GTE, null, SloWindow.FULL),
                def("apdex", "*", SloMetric.APDEX, 0, 0.9, Comparison.GTE, null, SloWindow.FULL)
        ), agg, 50);

        assertEquals(6, evs.size());
        assertTrue(evs.get(0).isPassed());
        assertEquals(95.0, evs.get(0).getActualValue());
        assertEquals("nearest-rank", evs.get(0).getPercentileMethod());
        assertEquals("full", evs.get(0).getWindow());
        assertEquals("GET /a", evs.get(0).getLabel());
        assertFalse(evs.get(1).isPassed());
        assertEquals(50.5, evs.get(2).getActualValue(), 1e-9);
        assertTrue(evs.get(2).isPassed());
        assertEquals(2.0, evs.get(3).getActualValue(), 1e-9);
        assertTrue(evs.get(3).isPassed());
        // 100 samples from T0+100 to T0+10_000+100 ms -> 100 / 10.0 s
        assertEquals(100 / 10.0, evs.get(4).getActualValue(), 1e-9);
        assertTrue(evs.get(4).isPassed());
        // T=50: satisfied 50, tolerating 50 (51..100 <= 200) -> (50 + 25) / 100
        assertEquals(0.75, evs.get(5).getActualValue(), 1e-9);
        assertFalse(evs.get(5).isPassed());
    }

    @Test
    void unknownLabelFailsAsSkippedWithAReason() {
        List<SLOAnalysisResult.SLOEvaluation> evs = SloEvaluator.evaluate(List.of(
                def("ghost", "GET /missing", SloMetric.LATENCY_PERCENTILE, 99, 100, Comparison.LTE,
                        PercentileMethod.NEAREST_RANK, SloWindow.STEADY_STATE)), hundredSamples(), 500);
        assertTrue(evs.get(0).isSkipped());
        assertFalse(evs.get(0).isPassed());
        assertTrue(evs.get(0).getAiHint().contains("GET /missing"));
    }

    @Test
    void legacyMetricsAreSupported() {
        StreamingAggregator agg = hundredSamples();
        List<SLOAnalysisResult.SLOEvaluation> evs = SloEvaluator.evaluate(List.of(
                def("mean", "*", SloMetric.LATENCY_MEAN, 0, 50.5, Comparison.LTE, null, SloWindow.FULL),
                def("success", "GET /a", SloMetric.SUCCESS_RATE_PCT, 0, 99, Comparison.GTE, null, SloWindow.FULL),
                def("count", "*", SloMetric.ERROR_COUNT, 0, 2, Comparison.EQ, null, SloWindow.FULL)
        ), agg, 500);
        assertEquals(50.5, evs.get(0).getActualValue(), 1e-9);
        assertTrue(evs.get(0).isPassed());
        assertEquals(98.0, evs.get(1).getActualValue(), 1e-9);
        assertFalse(evs.get(1).isPassed());
        assertEquals(2.0, evs.get(2).getActualValue(), 1e-9);
        assertTrue(evs.get(2).isPassed());
    }

    @Test
    void emptyRunFailsEveryLatencySlo() {
        List<SLOAnalysisResult.SLOEvaluation> evs = SloEvaluator.evaluate(List.of(
                def("p99", "*", SloMetric.LATENCY_PERCENTILE, 99, 100, Comparison.LTE,
                        PercentileMethod.NEAREST_RANK, SloWindow.FULL)), new StreamingAggregator(), 500);
        assertFalse(evs.get(0).isPassed());
        assertTrue(evs.get(0).isSkipped());
    }
}
