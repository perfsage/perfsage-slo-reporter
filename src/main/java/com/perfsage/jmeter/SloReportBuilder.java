package com.perfsage.jmeter;

import com.perfsage.jmeter.analysis.SimpleAnomalyDetector;
import com.perfsage.jmeter.report.HintCatalog;
import com.perfsage.jmeter.slo.Comparison;
import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.slo.SloEvaluator;
import com.perfsage.jmeter.slo.SloMetric;
import com.perfsage.jmeter.slo.SloWindow;
import com.perfsage.jmeter.stats.StreamingAggregator;
import com.perfsage.jmeter.stats.WindowStats;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Builds the {@link SLOAnalysisResult} report from the streaming aggregates. */
public final class SloReportBuilder {

    /** SLO source for the Backend Listener parameters (latency per label, throughput, availability). */
    public static final String SOURCE_PARAMETERS = "listener parameters";
    public static final String SOURCE_PROPERTIES = "perfsage.slo properties";
    static final String THROUGHPUT_ID = "throughput:rps";
    static final String AVAILABILITY_ID = "availability:success_rate";

    private SloReportBuilder() {
    }

    /**
     * The SLOs implied by the listener parameters since SLO Reporter 0.1: {@code p<percentileThreshold>}
     * latency per label (nearest rank, full run), throughput and success rate over the whole run.
     */
    public static List<SloDefinition> legacyParameterSlos(ListenerSettings s, List<String> labels) {
        List<SloDefinition> out = new ArrayList<>();
        for (String label : labels) {
            out.add(new SloDefinition("p" + s.percentileThreshold() + "_latency:" + label, label,
                    SloMetric.LATENCY_PERCENTILE, s.percentileThreshold(), s.latencyThresholdMs(), Comparison.LTE,
                    PercentileMethod.NEAREST_RANK, SloWindow.FULL, false, null, SOURCE_PARAMETERS));
        }
        out.add(new SloDefinition(THROUGHPUT_ID, StreamingAggregator.OVERALL, SloMetric.THROUGHPUT_RPS, 0,
                s.targetRps(), Comparison.GTE, null, SloWindow.FULL, false, null, SOURCE_PARAMETERS));
        out.add(new SloDefinition(AVAILABILITY_ID, StreamingAggregator.OVERALL, SloMetric.SUCCESS_RATE_PCT, 0,
                s.successRateTargetPercent(), Comparison.GTE, null, SloWindow.FULL, false, null, SOURCE_PARAMETERS));
        return out;
    }

    public static SLOAnalysisResult build(StreamingAggregator agg, List<SloDefinition> slos, String sloSource,
                                          ListenerSettings s) {
        WindowStats overall = agg.stats(StreamingAggregator.OVERALL, SloWindow.FULL);
        SLOAnalysisResult result = new SLOAnalysisResult();
        boolean legacy = SOURCE_PARAMETERS.equals(sloSource);
        result.setConfigName(legacy ? "BackendListenerContext" : sloSource);
        result.setTestEndTime(System.currentTimeMillis());
        result.setTotalSamples(overall.count());
        result.setTotalSuccess(overall.count() - overall.errors());
        result.setTotalErrors(overall.errors());
        result.setAggregateSuccessRate(overall.successRatePct());
        result.setAggregateErrorRate(overall.errorRatePct());
        result.setAggregateAvgResponseTime(overall.count() == 0 ? 0.0 : overall.meanMs());
        result.setHintSource(HintCatalog.SOURCE_STATIC);

        Map<String, SLOAnalysisResult.LabelMetrics> labelMetrics = new LinkedHashMap<>();
        for (String label : agg.labelNames()) {
            WindowStats w = agg.stats(label, SloWindow.FULL);
            SLOAnalysisResult.LabelMetrics m = new SLOAnalysisResult.LabelMetrics();
            m.setSuccessCount(toInt(w.count() - w.errors()));
            m.setErrorCount(toInt(w.errors()));
            m.setAvgResponseTime(w.meanMs());
            m.setMinResponseTime(Math.round(w.minMs()));
            m.setMaxResponseTime(Math.round(w.maxMs()));
            m.setP90ResponseTime(Math.round(w.percentile(90, PercentileMethod.NEAREST_RANK)));
            m.setP95ResponseTime(Math.round(w.percentile(95, PercentileMethod.NEAREST_RANK)));
            m.setP99ResponseTime(Math.round(w.percentile(99, PercentileMethod.NEAREST_RANK)));
            labelMetrics.put(label, m);
        }
        result.setLabelMetrics(labelMetrics);

        List<SLOAnalysisResult.SLOEvaluation> evaluations = SloEvaluator.evaluate(slos, agg, s.apdexThresholdMs());
        if (legacy) {
            applyLegacySeverityAndHints(evaluations);
        }
        result.setSloEvaluations(evaluations);
        result.setAnomalies(SimpleAnomalyDetector.analyze(labelMetrics, s.latencyThresholdMs(), overall.errorRatePct()));
        result.setSuggestions(suggestions(evaluations, agg.failureReasons(), legacy, s, overall));
        return result;
    }

    /** Severity and hint wording of SLO Reporter 0.1 for the listener-parameter SLOs. */
    private static void applyLegacySeverityAndHints(List<SLOAnalysisResult.SLOEvaluation> evaluations) {
        for (SLOAnalysisResult.SLOEvaluation ev : evaluations) {
            if (ev.isSkipped()) {
                continue;
            }
            double actual = ev.getActualValue();
            double target = ev.getTarget();
            if (ev.getSloId().equals(THROUGHPUT_ID)) {
                ev.setCritical(actual < target * 0.8);
                ev.setAiHint(HintCatalog.throughputHint(actual, target, ev.isPassed()));
            } else if (ev.getSloId().equals(AVAILABILITY_ID)) {
                ev.setCritical(actual < Math.min(95.0, target - 1));
                ev.setAiHint(HintCatalog.availabilityHint(actual, target, ev.isPassed()));
            } else {
                ev.setCritical(actual > Math.max(1000.0, target * 2));
                ev.setAiHint(HintCatalog.latencyHint(Math.round(actual), target, ev.isPassed()));
            }
        }
    }

    private static List<String> suggestions(List<SLOAnalysisResult.SLOEvaluation> evaluations,
                                            Map<String, Long> failureReasons, boolean legacy, ListenerSettings s,
                                            WindowStats overall) {
        List<String> out = new ArrayList<>();
        if (legacy) {
            boolean latencyMissed = evaluations.stream()
                    .anyMatch(e -> e.getSloId().contains("_latency:") && !e.isSkipped() && !e.isPassed());
            if (overall.successRatePct() < s.successRateTargetPercent()) {
                out.add("[HIGH] Reduce error rate: implement retry mechanisms and circuit breakers");
            }
            if (latencyMissed) {
                out.add("[MEDIUM] Improve response latency: add caching and optimize database queries");
            }
            if (overall.throughputRps() < s.targetRps()) {
                out.add("[MEDIUM] Scale application resources: increase replicas or upgrade instance types");
            }
        } else {
            for (SLOAnalysisResult.SLOEvaluation e : evaluations) {
                if (e.isPassed()) {
                    continue;
                }
                String verdict = e.isSkipped() ? "NOT EVALUATED" : e.isCritical() ? "FAILED" : "MISSED";
                String actual = e.isSkipped() ? "n/a" : String.format("%.2f %s", e.getActualValue(), e.getUnit());
                out.add(String.format("[%s] SLO '%s' %s: %s %s %s. Actual: %s",
                        e.isCritical() ? "CRITICAL" : "WARNING", e.getSloId(), verdict, e.getMetricType(),
                        e.getOperator(), e.getTarget(), actual));
            }
        }
        if (!failureReasons.isEmpty()) {
            out.add("[INFO] Top failure reasons: " + summarize(failureReasons));
        }
        return out;
    }

    private static String summarize(Map<String, Long> reasons) {
        return reasons.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .limit(5)
                .map(e -> e.getKey() + " (" + e.getValue() + ")")
                .reduce((a, b) -> a + "; " + b)
                .orElse("");
    }

    private static int toInt(long v) {
        return (int) Math.min(Integer.MAX_VALUE, v);
    }
}
