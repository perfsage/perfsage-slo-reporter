package com.perfsage.jmeter.slo;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacySloPropertiesTest {

    private static Properties sampleProperties() throws Exception {
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("samples/slo.properties"))) {
            p.load(in);
        }
        return p;
    }

    @Test
    void parsesTheShippedSampleFile() throws Exception {
        LegacySloProperties s = LegacySloProperties.parse(sampleProperties());
        assertTrue(s.enabled());
        assertTrue(s.formats().contains("html"));
        assertTrue(s.formats().contains("json"));
        assertFalse(s.exitOnFailure());
        List<SloDefinition> rules = s.rules();
        assertEquals(4, rules.size());

        SloDefinition response = rules.stream().filter(r -> r.id().equals("Homepage Response Time")).findFirst().orElseThrow();
        assertEquals(SloMetric.LATENCY_PERCENTILE, response.metric());
        assertEquals(95.0, response.percentile());
        assertEquals(500.0, response.threshold());
        assertEquals(Comparison.LTE, response.comparison());
        assertEquals(PercentileMethod.NEAREST_RANK, response.method());
        assertEquals(SloWindow.FULL, response.window());
        assertEquals("*", response.label());

        SloDefinition error = rules.stream().filter(r -> r.id().equals("API Error Rate")).findFirst().orElseThrow();
        assertEquals(SloMetric.ERROR_RATE_PCT, error.metric());
        assertEquals(1.0, error.threshold());

        SloDefinition tps = rules.stream().filter(r -> r.id().equals("Throughput")).findFirst().orElseThrow();
        assertEquals(SloMetric.THROUGHPUT_RPS, tps.metric());
        assertEquals(Comparison.GTE, tps.comparison());
    }

    @Test
    void secondsAreConvertedAndOptionalKeysApply() {
        Properties p = new Properties();
        p.setProperty("perfsage.slo.checkout.unit", "s");
        p.setProperty("perfsage.slo.checkout.operator", "lt");
        p.setProperty("perfsage.slo.checkout.threshold", "1.5");
        p.setProperty("perfsage.slo.checkout.percentile", "90");
        p.setProperty("perfsage.slo.checkout.label", "POST /checkout");
        p.setProperty("perfsage.slo.checkout.method", "linear");
        p.setProperty("perfsage.slo.checkout.window", "steady-state");
        p.setProperty("perfsage.slo.mean.unit", "ms");
        p.setProperty("perfsage.slo.mean.threshold", "200");
        p.setProperty("perfsage.slo.errs.unit", "count");
        p.setProperty("perfsage.slo.errs.threshold", "0");
        LegacySloProperties s = LegacySloProperties.parse(p);
        SloDefinition c = s.rules().stream().filter(r -> r.id().equals("checkout")).findFirst().orElseThrow();
        assertEquals(1500.0, c.threshold());
        assertEquals(Comparison.LT, c.comparison());
        assertEquals("POST /checkout", c.label());
        assertEquals(PercentileMethod.LINEAR, c.method());
        assertEquals(SloWindow.STEADY_STATE, c.window());
        SloDefinition mean = s.rules().stream().filter(r -> r.id().equals("mean")).findFirst().orElseThrow();
        assertEquals(SloMetric.LATENCY_MEAN, mean.metric());
        assertEquals(Comparison.LTE, mean.comparison(), "operator defaults to lte");
        SloDefinition errs = s.rules().stream().filter(r -> r.id().equals("errs")).findFirst().orElseThrow();
        assertEquals(SloMetric.ERROR_COUNT, errs.metric());
        assertNull(s.reportDir());
    }

    @Test
    void invalidValuesAreExplicitErrors() {
        Properties p = new Properties();
        p.setProperty("perfsage.slo.rt.unit", "ms");
        p.setProperty("perfsage.slo.rt.threshold", "fast");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> LegacySloProperties.parse(p));
        assertTrue(e.getMessage().contains("perfsage.slo.rt.threshold"), e.getMessage());
        assertTrue(e.getMessage().contains("fast"), e.getMessage());

        Properties q = new Properties();
        q.setProperty("perfsage.slo.rt.unit", "furlongs");
        q.setProperty("perfsage.slo.rt.threshold", "3");
        e = assertThrows(IllegalArgumentException.class, () -> LegacySloProperties.parse(q));
        assertTrue(e.getMessage().contains("furlongs"), e.getMessage());

        Properties r = new Properties();
        r.setProperty("perfsage.slo.rt.unit", "ms");
        e = assertThrows(IllegalArgumentException.class, () -> LegacySloProperties.parse(r));
        assertTrue(e.getMessage().contains("perfsage.slo.rt.threshold"), e.getMessage());
    }

    @Test
    void disabledAndEmptyConfigurations() {
        Properties p = new Properties();
        p.setProperty("perfsage.slo.enabled", "false");
        assertFalse(LegacySloProperties.parse(p).enabled());
        assertTrue(LegacySloProperties.parse(new Properties()).rules().isEmpty());
        assertTrue(LegacySloProperties.parse(new Properties()).enabled());
    }
}
