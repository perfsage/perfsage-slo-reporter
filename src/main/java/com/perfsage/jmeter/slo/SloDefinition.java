package com.perfsage.jmeter.slo;

/**
 * One SLO from any source ({@code perfsage.yaml}, {@code perfsage.slo.*} properties or the
 * listener parameters).
 *
 * @param id         name shown in reports
 * @param label      transaction name, or {@code *} for the whole run
 * @param percentile 0..100 for {@link SloMetric#LATENCY_PERCENTILE}, ignored otherwise
 * @param method     percentile method; required for percentile SLOs
 * @param source     where the SLO was defined (for reports)
 */
public record SloDefinition(String id, String label, SloMetric metric, double percentile, double threshold,
                            Comparison comparison, PercentileMethod method, SloWindow window, boolean critical,
                            String hint, String source) {

    public SloDefinition {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("SLO id must not be blank");
        }
        if (metric == null || comparison == null || window == null) {
            throw new IllegalArgumentException("SLO '" + id + "' needs a metric, comparison and window; got "
                    + metric + ", " + comparison + ", " + window);
        }
        if (metric == SloMetric.LATENCY_PERCENTILE) {
            if (method == null) {
                throw new IllegalArgumentException("SLO '" + id + "' is a percentile SLO and needs a percentile method");
            }
            if (!(percentile > 0 && percentile <= 100)) {
                throw new IllegalArgumentException("SLO '" + id + "' percentile must be in (0, 100], got " + percentile);
            }
        }
        label = label == null || label.isEmpty() ? "*" : label;
    }

    /** Short metric name, e.g. {@code p95}, {@code error_rate_pct}. */
    public String metricName() {
        return switch (metric) {
            case LATENCY_PERCENTILE -> "p" + (percentile == Math.rint(percentile)
                    ? String.valueOf((long) percentile) : String.valueOf(percentile));
            case LATENCY_MEAN -> "mean";
            case ERROR_RATE_PCT -> "error_rate_pct";
            case SUCCESS_RATE_PCT -> "success_rate_pct";
            case ERROR_COUNT -> "error_count";
            case THROUGHPUT_RPS -> "throughput_rps";
            case APDEX -> "apdex";
        };
    }
}
