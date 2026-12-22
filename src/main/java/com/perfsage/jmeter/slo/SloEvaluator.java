package com.perfsage.jmeter.slo;

import com.perfsage.jmeter.SLOAnalysisResult;
import com.perfsage.jmeter.stats.StreamingAggregator;
import com.perfsage.jmeter.stats.WindowStats;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Evaluates {@link SloDefinition}s against the streaming aggregates at the end of a run. */
public final class SloEvaluator {

    private SloEvaluator() {
    }

    /**
     * @param apdexThresholdMs Apdex T in milliseconds (satisfied {@code <= T}, tolerating {@code <= 4T})
     */
    public static List<SLOAnalysisResult.SLOEvaluation> evaluate(List<SloDefinition> slos, StreamingAggregator agg,
                                                                 double apdexThresholdMs) {
        List<SLOAnalysisResult.SLOEvaluation> out = new ArrayList<>();
        for (SloDefinition slo : slos) {
            out.add(evaluate(slo, agg, apdexThresholdMs));
        }
        return out;
    }

    static SLOAnalysisResult.SLOEvaluation evaluate(SloDefinition slo, StreamingAggregator agg, double apdexThresholdMs) {
        SLOAnalysisResult.SLOEvaluation ev = new SLOAnalysisResult.SLOEvaluation();
        ev.setSloId(slo.id());
        ev.setLabel(slo.label());
        ev.setMetricType(slo.metric().reportType());
        ev.setUnit(slo.metric().unit());
        ev.setOperator(slo.comparison().name());
        ev.setTarget(slo.threshold());
        ev.setWindow(slo.window().yamlName());
        ev.setSource(slo.source());
        ev.setCritical(slo.critical());
        if (slo.metric() == SloMetric.LATENCY_PERCENTILE) {
            ev.setPercentileMethod(slo.method().yamlName());
        }

        if (!agg.hasLabel(slo.label())) {
            ev.setSkipped(true);
            ev.setPassed(false);
            ev.setAiHint(StreamingAggregator.OVERALL.equals(slo.label())
                    ? "No samples were recorded, so SLO '" + slo.id() + "' cannot pass."
                    : "Label '" + slo.label() + "' did not appear in this run; check the SLO label matches the sampler name.");
            return ev;
        }
        WindowStats stats = agg.stats(slo.label(), slo.window());
        if (stats.count() == 0) {
            ev.setSkipped(true);
            ev.setPassed(false);
            ev.setAiHint("No samples for '" + slo.label() + "' fell in the " + slo.window().yamlName() + " window.");
            return ev;
        }
        double actual = switch (slo.metric()) {
            case LATENCY_PERCENTILE -> stats.percentile(slo.percentile(), slo.method());
            case LATENCY_MEAN -> stats.meanMs();
            case ERROR_RATE_PCT -> stats.errorRatePct();
            case SUCCESS_RATE_PCT -> stats.successRatePct();
            case ERROR_COUNT -> stats.errors();
            case THROUGHPUT_RPS -> stats.throughputRps();
            case APDEX -> stats.apdex(apdexThresholdMs);
        };
        if (Double.isNaN(actual)) {
            ev.setSkipped(true);
            ev.setPassed(false);
            ev.setAiHint("Metric " + slo.metricName() + " is not available for the " + slo.window().yamlName()
                    + " window; use window: full for mean latency.");
            return ev;
        }
        boolean passed = slo.comparison().passes(actual, slo.threshold());
        ev.setActualValue(actual);
        ev.setPassed(passed);
        ev.setSkipped(false);
        ev.setAiHint(slo.hint() != null ? slo.hint() : describe(slo, actual, passed));
        return ev;
    }

    private static String describe(SloDefinition slo, double actual, boolean passed) {
        String scope = StreamingAggregator.OVERALL.equals(slo.label()) ? "the whole run" : "'" + slo.label() + "'";
        return String.format("%s for %s is %.2f %s (%s %s %.2f, %s window) -> %s.",
                slo.metricName(), scope, actual, slo.metric().unit(), passed ? "meets" : "misses",
                slo.comparison().name().toLowerCase(Locale.ROOT), slo.threshold(), slo.window().yamlName(),
                passed ? "pass" : "fail");
    }
}
