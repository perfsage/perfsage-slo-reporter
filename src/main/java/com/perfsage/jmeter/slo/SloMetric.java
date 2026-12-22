package com.perfsage.jmeter.slo;

/**
 * What an SLO measures. {@code perfsage.yaml} uses p50/p90/p95/p99 ({@link #LATENCY_PERCENTILE}),
 * {@code error_rate_pct}, {@code throughput_rps} and {@code apdex}; the other metrics exist for the
 * legacy {@code perfsage.slo.*} properties and the JSON config of {@code SLOReporter}.
 */
public enum SloMetric {
    LATENCY_PERCENTILE("RESPONSE_TIME", "ms"),
    LATENCY_MEAN("RESPONSE_TIME", "ms"),
    ERROR_RATE_PCT("ERROR_RATE", "percent"),
    SUCCESS_RATE_PCT("SUCCESS_RATE", "percent"),
    ERROR_COUNT("ERROR_COUNT", "count"),
    THROUGHPUT_RPS("THROUGHPUT", "req/s"),
    APDEX("APDEX", "score");

    private final String reportType;
    private final String unit;

    SloMetric(String reportType, String unit) {
        this.reportType = reportType;
        this.unit = unit;
    }

    /** Value of {@code metricType} in the JSON report (kept compatible with SLO Reporter 0.1). */
    public String reportType() {
        return reportType;
    }

    public String unit() {
        return unit;
    }
}
