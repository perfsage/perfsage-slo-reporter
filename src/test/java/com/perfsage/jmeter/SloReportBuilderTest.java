package com.perfsage.jmeter;

import com.perfsage.jmeter.slo.Comparison;
import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.slo.SloMetric;
import com.perfsage.jmeter.slo.SloWindow;
import com.perfsage.jmeter.stats.StreamingAggregator;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SloReportBuilderTest {

    private static final long T0 = 1_797_948_000_000L;

    /** 100 s run: label A takes 1..100 ms, label B always 900 ms; one failure in B. */
    private static StreamingAggregator sampleRun() {
        StreamingAggregator agg = new StreamingAggregator();
        for (int i = 0; i < 100; i++) {
            agg.add("A", T0 + i * 1_000L, i + 1, true, null);
            agg.add("B", T0 + i * 1_000L, 900, i != 50, i == 50 ? "HTTP 500" : null);
        }
        return agg;
    }

    private static ListenerSettings settings(Map<String, String> params) {
        return ListenerSettings.resolve(params, new Properties(), Map.of(), null);
    }

    @Test
    void legacyParametersKeepTheirSloIdsAndComputeThroughputOverTheRun() {
        StreamingAggregator agg = sampleRun();
        ListenerSettings s = settings(Map.of("targetRps", "1.5", "latencyThresholdMs", "500",
                "analysisWindowSeconds", "60", "successRateTargetPercent", "99"));
        List<SloDefinition> slos = SloReportBuilder.legacyParameterSlos(s, agg.labelNames());
        SLOAnalysisResult r = SloReportBuilder.build(agg, slos, SloReportBuilder.SOURCE_PARAMETERS, s);

        assertEquals("BackendListenerContext", r.getConfigName());
        assertEquals(List.of("p99_latency:A", "p99_latency:B", "throughput:rps", "availability:success_rate"),
                r.getSloEvaluations().stream().map(SLOAnalysisResult.SLOEvaluation::getSloId).toList());
        SLOAnalysisResult.SLOEvaluation a = r.getSloEvaluations().get(0);
        assertEquals(99.0, a.getActualValue());
        assertTrue(a.isPassed());
        SLOAnalysisResult.SLOEvaluation b = r.getSloEvaluations().get(1);
        assertEquals(900.0, b.getActualValue());
        assertFalse(b.isPassed());
        SLOAnalysisResult.SLOEvaluation rps = r.getSloEvaluations().get(2);
        assertEquals(200 / 99.9, rps.getActualValue(), 1e-9, "throughput is samples / run duration");
        assertTrue(rps.isPassed());
        SLOAnalysisResult.SLOEvaluation avail = r.getSloEvaluations().get(3);
        assertEquals(99.5, avail.getActualValue(), 1e-9);
        assertTrue(avail.isPassed());
        assertFalse(r.getAllSlosPassed());

        assertEquals(200L, r.getTotalSamples());
        assertEquals(1L, r.getTotalErrors());
        SLOAnalysisResult.LabelMetrics am = r.getLabelMetrics().get("A");
        assertEquals(1L, am.getMinResponseTime());
        assertEquals(100L, am.getMaxResponseTime());
        assertEquals(90L, am.getP90ResponseTime());
        assertEquals(95L, am.getP95ResponseTime());
        assertEquals(50.5, am.getAvgResponseTime(), 1e-9);
        assertEquals(99, r.getLabelMetrics().get("B").getSuccessCount());
        assertTrue(r.getSuggestions().stream().anyMatch(x -> x.contains("HTTP 500 (1)")), r.getSuggestions().toString());
    }

    @Test
    void percentileThresholdChoosesTheLatencyPercentile() {
        StreamingAggregator agg = sampleRun();
        ListenerSettings s = settings(Map.of("percentileThreshold", "95"));
        List<SloDefinition> slos = SloReportBuilder.legacyParameterSlos(s, agg.labelNames());
        SLOAnalysisResult r = SloReportBuilder.build(agg, slos, SloReportBuilder.SOURCE_PARAMETERS, s);
        assertEquals("p95_latency:A", r.getSloEvaluations().get(0).getSloId());
        assertEquals(95.0, r.getSloEvaluations().get(0).getActualValue());
    }

    @Test
    void declaredSlosCarryMethodWindowAndSource() {
        StreamingAggregator agg = sampleRun();
        ListenerSettings s = settings(Map.of());
        List<SloDefinition> slos = List.of(
                new SloDefinition("a-p95", "A", SloMetric.LATENCY_PERCENTILE, 95, 96, Comparison.LTE,
                        PercentileMethod.LINEAR, SloWindow.FULL, true, null, "perfsage.yaml"),
                new SloDefinition("errors", "*", SloMetric.ERROR_RATE_PCT, 0, 1, Comparison.LTE,
                        null, SloWindow.STEADY_STATE, false, null, "perfsage.yaml"));
        SLOAnalysisResult r = SloReportBuilder.build(agg, slos, "perfsage.yaml (/x/perfsage.yaml)", s);
        assertEquals("perfsage.yaml (/x/perfsage.yaml)", r.getConfigName());
        SLOAnalysisResult.SLOEvaluation p95 = r.getSloEvaluations().get(0);
        assertEquals("linear", p95.getPercentileMethod());
        assertEquals("full", p95.getWindow());
        assertEquals(95.05, p95.getActualValue(), 1e-9);
        assertTrue(p95.isPassed());
        assertTrue(r.getAllSlosPassed());
        assertTrue(r.getSuggestions().stream().noneMatch(x -> x.startsWith("[CRITICAL]")));
    }
}
