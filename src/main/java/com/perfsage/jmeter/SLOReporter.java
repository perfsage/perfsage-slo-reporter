package com.perfsage.jmeter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.perfsage.jmeter.slo.Comparison;
import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.slo.SloMetric;
import com.perfsage.jmeter.slo.SloWindow;
import com.perfsage.jmeter.stats.StreamingAggregator;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.util.JMeterUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * PerfSage SLO Reporter - A JMeter Reporter that analyzes test results
 * against defined SLOs (Service Level Objectives) and generates
 * intelligent performance reports with AI-powered suggestions.
 *
 * To use: Add the JAR to JMeter's lib/ext directory, then reference
 * in jmeter.properties: slo.reporter.config.path=/path/to/slo-config.json
 */
public class SLOReporter {
    private static final Logger LOG = LoggerFactory.getLogger(SLOReporter.class);
    private static final long serialVersionUID = 1L;
    public static final String CONFIG_PATH_PROPERTY = "SLOReporter.configPath";
    public static final String OUTPUT_PATH_PROPERTY = "SLOReporter.outputPath";
    private SLOConfig sloConfig;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final StreamingAggregator aggregator = new StreamingAggregator();

    private String getPropertyAsString(String propertyName) {
        if (propertyName == null || propertyName.isBlank() || JMeterUtils.getJMeterProperties() == null) {
            return null;
        }
        return JMeterUtils.getProperty(propertyName);
    }

    /**
     * Load SLO configuration from JSON file.
     */
    private void loadConfig() {
        String configPath = getPropertyAsString(CONFIG_PATH_PROPERTY);
        if (configPath == null || configPath.trim().isEmpty()) {
            configPath = JMeterUtils.getPropDefault("slo.reporter.config.path", "slo-config.json");
        }
        File configFile = new File(configPath);
        if (!configFile.exists()) {
            LOG.warn("SLO config file not found: {}. Using default empty config.", configPath);
            sloConfig = new SLOConfig();
            sloConfig.setName("Default SLO Config");
            sloConfig.setDescription("No config file found - using defaults");
            return;
        }
        try {
            sloConfig = objectMapper.readValue(configFile, SLOConfig.class);
            LOG.info("Loaded SLO config: {} - {} SLOs defined", sloConfig.getName(), sloConfig.getSlos() != null ? sloConfig.getSlos().size() : 0);
        } catch (IOException e) {
            LOG.error("Failed to parse SLO config file: {}", configPath, e);
            sloConfig = new SLOConfig();
        }
    }

    /**
     * Called for each sample result during test execution. Only aggregates are kept, so memory does not
     * grow with the number of samples.
     */
    public void sampleOccurred(SampleResult sampleResult) {
        aggregator.add(sampleResult.getSampleLabel(), sampleResult.getStartTime(), sampleResult.getTime(),
                sampleResult.isSuccessful(), sampleResult.isSuccessful() ? null : sampleResult.getResponseMessage());
    }

    /**
     * Called when test run completes - generate SLO analysis report.
     */
    public void testEnded(String host) {
        LOG.info("SLOReporter: Test ended on host: {}", host);
        analyzeAndReport();
    }

    /**
     * Analyze the aggregates against SLOs and generate report.
     */
    private void analyzeAndReport() {
        if (aggregator.totalSamples() == 0) {
            LOG.warn("No samples collected - skipping SLO analysis");
            return;
        }
        loadConfig();
        List<SloDefinition> definitions = new ArrayList<>();
        List<SLOAnalysisResult.SLOEvaluation> unsupported = new ArrayList<>();
        if (sloConfig.getSlos() != null) {
            for (SLOConfig.SLODefinition slo : sloConfig.getSlos()) {
                SloDefinition def = toDefinition(slo);
                if (def != null) {
                    definitions.add(def);
                } else {
                    unsupported.add(skipped(slo));
                }
            }
        }
        ListenerSettings defaults = ListenerSettings.resolve(Map.of(), new Properties(), Map.of(), null);
        SLOAnalysisResult analysisResult = SloReportBuilder.build(aggregator, definitions,
                sloConfig.getName() != null ? sloConfig.getName() : "SLO config", defaults);
        List<SLOAnalysisResult.SLOEvaluation> evaluations = new ArrayList<>(analysisResult.getSloEvaluations());
        evaluations.addAll(unsupported);
        analysisResult.setSloEvaluations(evaluations);
        // Generate AI suggestions
        generateAISuggestions(analysisResult);
        // Write report
        writeReport(analysisResult);
        LOG.info("SLO analysis complete. Report written to: {}", getOutputPath());
    }

    /** Maps a JSON SLO definition; null for metric types this version cannot evaluate. */
    private static SloDefinition toDefinition(SLOConfig.SLODefinition slo) {
        String type = slo.getMetricType() == null ? "" : slo.getMetricType().toUpperCase(Locale.ROOT);
        SloMetric metric;
        switch (type) {
            case "RESPONSE_TIME":
                metric = slo.getPercentile() != null ? SloMetric.LATENCY_PERCENTILE : SloMetric.LATENCY_MEAN;
                break;
            case "ERROR_RATE":
                metric = SloMetric.ERROR_RATE_PCT;
                break;
            case "SUCCESS_RATE":
                metric = SloMetric.SUCCESS_RATE_PCT;
                break;
            case "THROUGHPUT":
                metric = SloMetric.THROUGHPUT_RPS;
                break;
            default:
                LOG.warn("Unknown SLO metric type: {}", slo.getMetricType());
                return null;
        }
        if (slo.getTarget() == null) {
            throw new IllegalArgumentException("SLO '" + slo.getId() + "' in the SLO config has no target");
        }
        Comparison cmp = Comparison.parse(slo.getOperator() != null ? slo.getOperator() : "LTE");
        double percentile = slo.getPercentile() != null ? slo.getPercentile() : 0;
        return new SloDefinition(slo.getId(), slo.getLabel(), metric, percentile, slo.getTarget(), cmp,
                PercentileMethod.NEAREST_RANK, SloWindow.FULL, Boolean.TRUE.equals(slo.getCritical()),
                slo.getAiHint(), "slo-config.json");
    }

    private static SLOAnalysisResult.SLOEvaluation skipped(SLOConfig.SLODefinition slo) {
        SLOAnalysisResult.SLOEvaluation evaluation = new SLOAnalysisResult.SLOEvaluation();
        evaluation.setSloId(slo.getId());
        evaluation.setMetricType(slo.getMetricType());
        evaluation.setCritical(Boolean.TRUE.equals(slo.getCritical()));
        evaluation.setTarget(slo.getTarget());
        evaluation.setUnit(slo.getUnit());
        evaluation.setOperator(slo.getOperator());
        evaluation.setSkipped(true);
        evaluation.setPassed(false);
        evaluation.setAiHint("Unknown SLO metric type '" + slo.getMetricType() + "'");
        return evaluation;
    }

    /**
     * Generate AI-powered suggestions based on SLO evaluations.
     */
    private void generateAISuggestions(SLOAnalysisResult result) {
        List<String> suggestions = new ArrayList<>();
        for (SLOAnalysisResult.SLOEvaluation eval : result.getSloEvaluations()) {
            if (!eval.isPassed()) {
                if (eval.isCritical()) {
                    suggestions.add(String.format(
                        "[CRITICAL] SLO '%s' FAILED: %s %s %s. Actual: %.2f %s",
                        eval.getSloId(), eval.getMetricType(), eval.getOperator(), eval.getTarget(), eval.getActualValue(), eval.getUnit()));
                    if (eval.getAiHint() != null && !eval.getAiHint().isEmpty()) {
                        suggestions.add(" AI Hint: " + eval.getAiHint());
                    }
                } else {
                    suggestions.add(String.format(
                        "[WARNING] SLO '%s' MISSED: %s %s %s. Actual: %.2f %s",
                        eval.getSloId(), eval.getMetricType(), eval.getOperator(), eval.getTarget(), eval.getActualValue(), eval.getUnit()));
                }
            }
        }
        // General recommendations
        if (result.getAggregateErrorRate() > 1.0) {
            suggestions.add(String.format(
                "[ADVISORY] Overall error rate is %.2f%%. Consider investigating failed requests.",
                result.getAggregateErrorRate()));
        }
        result.setSuggestions(suggestions);
    }

    /**
     * Write analysis report to output file (JSON).
     */
    private void writeReport(SLOAnalysisResult result) {
        try {
            String outputPath = getOutputPath();
            File outputFile = new File(outputPath);
            objectMapper.writerWithDefaultPrettyPrinter().writeValue(outputFile, result);
            LOG.info("SLO report written to: {}", outputFile.getAbsolutePath());
        } catch (IOException e) {
            LOG.error("Failed to write SLO report", e);
        }
    }

    private String getOutputPath() {
        String path = getPropertyAsString(OUTPUT_PATH_PROPERTY);
        if (path == null || path.trim().isEmpty()) {
            path = JMeterUtils.getPropDefault("slo.reporter.output.path", "slo-report.json");
        }
        return path;
    }
}
