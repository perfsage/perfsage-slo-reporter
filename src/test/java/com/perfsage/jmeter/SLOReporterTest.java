package com.perfsage.jmeter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.util.JMeterUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SLOReporterTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void evaluatesJsonConfiguredSlosIncludingThroughputWithoutHoldingSamples(@TempDir Path dir) throws Exception {
        Path props = dir.resolve("jmeter.properties");
        Files.writeString(props, "");
        JMeterUtils.loadJMeterProperties(props.toString());
        Path config = dir.resolve("slo-config.json");
        Files.writeString(config, """
                {"name": "checkout", "slos": [
                  {"id": "a-p95", "metricType": "RESPONSE_TIME", "label": "A", "percentile": 95, "operator": "LTE", "target": 96, "unit": "ms"},
                  {"id": "rps", "metricType": "THROUGHPUT", "operator": "GTE", "target": 1.5, "unit": "req/s"},
                  {"id": "errors", "metricType": "ERROR_RATE", "operator": "<=", "target": 1, "unit": "percent", "critical": true}
                ]}""");
        Path out = dir.resolve("out.json");
        JMeterUtils.setProperty(SLOReporter.CONFIG_PATH_PROPERTY, config.toString());
        JMeterUtils.setProperty(SLOReporter.OUTPUT_PATH_PROPERTY, out.toString());

        SLOReporter reporter = new SLOReporter();
        long t0 = 1_797_948_000_000L;
        for (int i = 0; i < 100; i++) {
            SampleResult sr = new SampleResult();
            sr.setSampleLabel("A");
            sr.setStampAndTime(t0 + i * 1_000L, i + 1);
            sr.setSuccessful(true);
            reporter.sampleOccurred(sr);
            SampleResult b = new SampleResult();
            b.setSampleLabel("B");
            b.setStampAndTime(t0 + i * 1_000L, 900);
            b.setSuccessful(i != 3);
            reporter.sampleOccurred(b);
        }
        reporter.testEnded("local");

        JsonNode report = JSON.readTree(out.toFile());
        assertEquals("checkout", report.get("configName").asText());
        assertEquals(200, report.get("totalSamples").asLong());
        JsonNode evals = report.get("sloEvaluations");
        assertEquals(95.0, evals.get(0).get("actualValue").asDouble());
        assertTrue(evals.get(0).get("passed").asBoolean());
        assertFalse(evals.get(1).get("skipped").asBoolean(), "throughput is evaluated since 1.0");
        assertEquals(200 / 99.9, evals.get(1).get("actualValue").asDouble(), 1e-9);
        assertEquals(0.5, evals.get(2).get("actualValue").asDouble(), 1e-9);
        assertTrue(evals.get(2).get("passed").asBoolean());
        assertEquals(100L, report.at("/labelMetrics/A/maxResponseTime").asLong());
    }
}
