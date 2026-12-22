package com.perfsage.jmeter;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Represents the analysis result produced by the SLO Reporter.
 * Contains computed metrics, SLO evaluations, and AI suggestions.
 * Written as a JSON report file.
 */
public class SLOAnalysisResult {

    /** Version of the analysis format */
    @JsonProperty("version")
    private String version = "1.1.0";

    /** Name of the SLO config used */
    @JsonProperty("configName")
    private String configName;

    /** Test end timestamp (Unix epoch ms) */
    @JsonProperty("testEndTime")
    private Long testEndTime;

    /** Total number of samples */
    @JsonProperty("totalSamples")
    private Long totalSamples;

    /** Total successful samples */
    @JsonProperty("totalSuccess")
    private Long totalSuccess;

    /** Total error samples */
    @JsonProperty("totalErrors")
    private Long totalErrors;

    /** Aggregate average response time (ms) */
    @JsonProperty("aggregateAvgResponseTime")
    private Double aggregateAvgResponseTime;

    /** Aggregate error rate (%) */
    @JsonProperty("aggregateErrorRate")
    private Double aggregateErrorRate;

    /** Aggregate success rate (%) */
    @JsonProperty("aggregateSuccessRate")
    private Double aggregateSuccessRate;

    /** Per-label metrics */
    @JsonProperty("labelMetrics")
    private Map<String, LabelMetrics> labelMetrics = new HashMap<>();

    /** SLO evaluations */
    @JsonProperty("sloEvaluations")
    private List<SLOEvaluation> sloEvaluations = new ArrayList<>();

    /** AI-generated suggestions */
    @JsonProperty("suggestions")
    private List<String> suggestions = new ArrayList<>();

    /** Whether all SLOs passed */
    @JsonProperty("allSlosPassed")
    private Boolean allSlosPassed;

    /**
     * Where textual hints come from. {@code static_catalog} = bundled templates (no LLM API).
     * Future: {@code openai}, {@code azure}, etc., when BYOK is wired.
     */
    @JsonProperty("hintSource")
    private String hintSource = "static_catalog";

    /** Statistical / heuristic anomaly notes (Phase 1); not from external AI APIs. */
    @JsonProperty("anomalies")
    private List<AnomalyFinding> anomalies = new ArrayList<>();

    /** Run identity, timeline and SLO source (since format 1.1.0). */
    @JsonProperty("run")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private RunInfo run;

    /** Live push to Reveal, when a Reveal URL was configured (since format 1.1.0). */
    @JsonProperty("reveal")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private RevealInfo reveal;

    /** SignalPilot load-test mode, when a SignalPilot URL was configured (since format 1.1.0). */
    @JsonProperty("signalPilot")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private SignalPilotInfo signalPilot;

    /**
     * @param steadyStateStartMs start of the steady-state window (Reveal's warmup rule)
     * @param sloSource          {@code perfsage.yaml}, {@code perfsage.slo properties} or {@code listener parameters}
     * @param percentileNote     how percentiles were computed and how accurate they are
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RunInfo(String runId, String producer, String project, String environment, String scenario,
                          Long startMs, Long steadyStateStartMs, Long endMs, String sloSource, String releaseAtStart,
                          String releaseAtEnd, String percentileNote, Long aggregatorRetainedBytes) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record RevealInfo(String url, String liveRunId, String reportId, boolean drained, String error,
                             long recordsOffered, long recordsDropped, long framesSent, long retries, long throttled,
                             long maxFramesPending, boolean abortRequested, String abortReason, String spoolDir) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SignalPilotInfo(String url, String runId, String analysisId, String error) {
    }

    public RunInfo getRun() {
        return run;
    }

    public void setRun(RunInfo run) {
        this.run = run;
    }

    public RevealInfo getReveal() {
        return reveal;
    }

    public void setReveal(RevealInfo reveal) {
        this.reveal = reveal;
    }

    public SignalPilotInfo getSignalPilot() {
        return signalPilot;
    }

    public void setSignalPilot(SignalPilotInfo signalPilot) {
        this.signalPilot = signalPilot;
    }

    public String getVersion() {
        return version;
    }

    public void setVersion(String version) {
        this.version = version;
    }

    public String getConfigName() {
        return configName;
    }

    public void setConfigName(String configName) {
        this.configName = configName;
    }

    public Long getTestEndTime() {
        return testEndTime;
    }

    public void setTestEndTime(Long testEndTime) {
        this.testEndTime = testEndTime;
    }

    public Long getTotalSamples() {
        return totalSamples;
    }

    public void setTotalSamples(Long totalSamples) {
        this.totalSamples = totalSamples;
    }

    public Long getTotalSuccess() {
        return totalSuccess;
    }

    public void setTotalSuccess(Long totalSuccess) {
        this.totalSuccess = totalSuccess;
    }

    public Long getTotalErrors() {
        return totalErrors;
    }

    public void setTotalErrors(Long totalErrors) {
        this.totalErrors = totalErrors;
    }

    public Double getAggregateAvgResponseTime() {
        return aggregateAvgResponseTime;
    }

    public void setAggregateAvgResponseTime(Double aggregateAvgResponseTime) {
        this.aggregateAvgResponseTime = aggregateAvgResponseTime;
    }

    public Double getAggregateErrorRate() {
        return aggregateErrorRate;
    }

    public void setAggregateErrorRate(Double aggregateErrorRate) {
        this.aggregateErrorRate = aggregateErrorRate;
    }

    public Double getAggregateSuccessRate() {
        return aggregateSuccessRate;
    }

    public void setAggregateSuccessRate(Double aggregateSuccessRate) {
        this.aggregateSuccessRate = aggregateSuccessRate;
    }

    public Map<String, LabelMetrics> getLabelMetrics() {
        return labelMetrics;
    }

    public void setLabelMetrics(Map<String, LabelMetrics> labelMetrics) {
        this.labelMetrics = labelMetrics;
    }

    public List<SLOEvaluation> getSloEvaluations() {
        return sloEvaluations;
    }

    public void setSloEvaluations(List<SLOEvaluation> sloEvaluations) {
        this.sloEvaluations = sloEvaluations;
        // Compute allSlosPassed
        if (sloEvaluations != null && !sloEvaluations.isEmpty()) {
            this.allSlosPassed = sloEvaluations.stream()
                    .noneMatch(e -> !e.isPassed());
        }
    }

    public List<String> getSuggestions() {
        return suggestions;
    }

    public void setSuggestions(List<String> suggestions) {
        this.suggestions = suggestions;
    }

    public Boolean getAllSlosPassed() {
        return allSlosPassed;
    }

    public void setAllSlosPassed(Boolean allSlosPassed) {
        this.allSlosPassed = allSlosPassed;
    }

    public String getHintSource() {
        return hintSource;
    }

    public void setHintSource(String hintSource) {
        this.hintSource = hintSource;
    }

    public List<AnomalyFinding> getAnomalies() {
        return anomalies;
    }

    public void setAnomalies(List<AnomalyFinding> anomalies) {
        this.anomalies = anomalies != null ? anomalies : new ArrayList<>();
    }

    /**
     * Metrics for a single label/sampler.
     */
    public static class LabelMetrics {

        @JsonProperty("successCount")
        private Integer successCount;

        @JsonProperty("errorCount")
        private Integer errorCount;

        @JsonProperty("avgResponseTime")
        private Double avgResponseTime;

        @JsonProperty("minResponseTime")
        private Long minResponseTime;

        @JsonProperty("maxResponseTime")
        private Long maxResponseTime;

        @JsonProperty("p90ResponseTime")
        private Long p90ResponseTime;

        @JsonProperty("p95ResponseTime")
        private Long p95ResponseTime;

        @JsonProperty("p99ResponseTime")
        private Long p99ResponseTime;

        public Integer getSuccessCount() {
            return successCount;
        }

        public void setSuccessCount(Integer successCount) {
            this.successCount = successCount;
        }

        public Integer getErrorCount() {
            return errorCount;
        }

        public void setErrorCount(Integer errorCount) {
            this.errorCount = errorCount;
        }

        public Double getAvgResponseTime() {
            return avgResponseTime;
        }

        public void setAvgResponseTime(Double avgResponseTime) {
            this.avgResponseTime = avgResponseTime;
        }

        public Long getMinResponseTime() {
            return minResponseTime;
        }

        public void setMinResponseTime(Long minResponseTime) {
            this.minResponseTime = minResponseTime;
        }

        public Long getMaxResponseTime() {
            return maxResponseTime;
        }

        public void setMaxResponseTime(Long maxResponseTime) {
            this.maxResponseTime = maxResponseTime;
        }

        public Long getP90ResponseTime() {
            return p90ResponseTime;
        }

        public void setP90ResponseTime(Long p90ResponseTime) {
            this.p90ResponseTime = p90ResponseTime;
        }

        public Long getP95ResponseTime() {
            return p95ResponseTime;
        }

        public void setP95ResponseTime(Long p95ResponseTime) {
            this.p95ResponseTime = p95ResponseTime;
        }

        public Long getP99ResponseTime() {
            return p99ResponseTime;
        }

        public void setP99ResponseTime(Long p99ResponseTime) {
            this.p99ResponseTime = p99ResponseTime;
        }
    }

    /**
     * Evaluation result for a single SLO.
     */
    public static class SLOEvaluation {

        @JsonProperty("sloId")
        private String sloId;

        @JsonProperty("metricType")
        private String metricType;

        @JsonProperty("target")
        private Double target;

        @JsonProperty("unit")
        private String unit;

        @JsonProperty("operator")
        private String operator;

        @JsonProperty("actualValue")
        private Double actualValue;

        @JsonProperty("passed")
        private Boolean passed;

        @JsonProperty("critical")
        private Boolean critical;

        @JsonProperty("skipped")
        private Boolean skipped;

        @JsonProperty("aiHint")
        private String aiHint;

        /** Transaction name the SLO applies to ({@code *} = whole run). */
        @JsonProperty("label")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String label;

        /** {@code nearest-rank}, {@code linear} or {@code ddsketch} for percentile SLOs. */
        @JsonProperty("percentileMethod")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String percentileMethod;

        /** {@code steady-state} or {@code full}. */
        @JsonProperty("window")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String window;

        /** Where the SLO was defined: perfsage.yaml, perfsage.slo properties or listener parameters. */
        @JsonProperty("source")
        @JsonInclude(JsonInclude.Include.NON_NULL)
        private String source;

        public String getLabel() {
            return label;
        }

        public void setLabel(String label) {
            this.label = label;
        }

        public String getPercentileMethod() {
            return percentileMethod;
        }

        public void setPercentileMethod(String percentileMethod) {
            this.percentileMethod = percentileMethod;
        }

        public String getWindow() {
            return window;
        }

        public void setWindow(String window) {
            this.window = window;
        }

        public String getSource() {
            return source;
        }

        public void setSource(String source) {
            this.source = source;
        }

        public String getSloId() {
            return sloId;
        }

        public void setSloId(String sloId) {
            this.sloId = sloId;
        }

        public String getMetricType() {
            return metricType;
        }

        public void setMetricType(String metricType) {
            this.metricType = metricType;
        }

        public Double getTarget() {
            return target;
        }

        public void setTarget(Double target) {
            this.target = target;
        }

        public String getUnit() {
            return unit;
        }

        public void setUnit(String unit) {
            this.unit = unit;
        }

        public String getOperator() {
            return operator;
        }

        public void setOperator(String operator) {
            this.operator = operator;
        }

        public Double getActualValue() {
            return actualValue;
        }

        public void setActualValue(Double actualValue) {
            this.actualValue = actualValue;
        }

        public Boolean isPassed() {
            return passed != null ? passed : false;
        }

        public void setPassed(Boolean passed) {
            this.passed = passed;
        }

        public Boolean isCritical() {
            return critical != null ? critical : false;
        }

        public void setCritical(Boolean critical) {
            this.critical = critical;
        }

        public Boolean isSkipped() {
            return skipped != null ? skipped : false;
        }

        public void setSkipped(Boolean skipped) {
            this.skipped = skipped;
        }

        public String getAiHint() {
            return aiHint;
        }

        public void setAiHint(String aiHint) {
            this.aiHint = aiHint;
        }
    }

    /**
     * Lightweight anomaly / insight row for reports and JSON export.
     */
    public static class AnomalyFinding {

        @JsonProperty("id")
        private String id;

        @JsonProperty("severity")
        private String severity;

        @JsonProperty("category")
        private String category;

        @JsonProperty("message")
        private String message;

        @JsonProperty("relatedLabel")
        private String relatedLabel;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getSeverity() {
            return severity;
        }

        public void setSeverity(String severity) {
            this.severity = severity;
        }

        public String getCategory() {
            return category;
        }

        public void setCategory(String category) {
            this.category = category;
        }

        public String getMessage() {
            return message;
        }

        public void setMessage(String message) {
            this.message = message;
        }

        public String getRelatedLabel() {
            return relatedLabel;
        }

        public void setRelatedLabel(String relatedLabel) {
            this.relatedLabel = relatedLabel;
        }
    }
}
