package com.perfsage.jmeter.config;

import com.perfsage.jmeter.slo.Comparison;
import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.slo.SloMetric;
import com.perfsage.jmeter.slo.SloWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerfsageYamlLoaderTest {

    private static Path fixture(String rel) throws URISyntaxException {
        return Paths.get(PerfsageYamlLoaderTest.class.getResource("/perfsage-spec/perfsage-yaml/" + rel).toURI());
    }

    @Test
    void theReadmeExampleLoads(@TempDir Path dir) throws Exception {
        String readme = Files.readString(Path.of("README.md"));
        int start = readme.indexOf("```yaml\n");
        int end = readme.indexOf("```", start + 8);
        assertTrue(start >= 0 && end > start, "README.md has no yaml example");
        String yaml = readme.substring(start + 8, end).stripIndent();
        Path file = dir.resolve("perfsage.yaml");
        Files.writeString(file, yaml);
        PerfsageProject p = PerfsageYamlLoader.load(file);
        assertEquals("shop", p.project());
        assertEquals(3, p.slos().size());
        assertEquals("https://reveal.internal:8080", p.revealUrl());
        assertEquals(PercentileMethod.NEAREST_RANK, p.slos().get(0).method());
        assertEquals(SloWindow.STEADY_STATE, p.slos().get(0).window());
    }

    @Test
    void loadsTheFullSpecFixture() throws Exception {
        PerfsageProject p = PerfsageYamlLoader.load(fixture("valid/full.yaml"));
        assertEquals("checkout", p.project());
        assertEquals(5, p.slos().size());

        SloDefinition p95 = p.slos().get(0);
        assertEquals("checkout-p95", p95.id());
        assertEquals("POST /checkout", p95.label());
        assertEquals(SloMetric.LATENCY_PERCENTILE, p95.metric());
        assertEquals(95.0, p95.percentile());
        assertEquals(800.0, p95.threshold());
        assertEquals(Comparison.LTE, p95.comparison());
        assertEquals(PercentileMethod.NEAREST_RANK, p95.method());
        assertEquals(SloWindow.STEADY_STATE, p95.window());

        SloDefinition p99 = p.slos().get(1);
        assertEquals("*", p99.label());
        assertEquals(PercentileMethod.DDSKETCH, p99.method());
        assertEquals(SloWindow.FULL, p99.window());

        assertEquals(SloMetric.ERROR_RATE_PCT, p.slos().get(2).metric());
        assertEquals(SloWindow.STEADY_STATE, p.slos().get(2).window(), "window defaults to steady-state");
        assertEquals(SloMetric.THROUGHPUT_RPS, p.slos().get(3).metric());
        assertEquals(Comparison.GTE, p.slos().get(3).comparison());
        assertEquals(SloMetric.APDEX, p.slos().get(4).metric());

        assertEquals("https://reveal.example.com", p.revealUrl());
        assertEquals("shop", p.signalPilotNamespace());
        PerfsageProject.Environment env = p.environment("perf-lab-2");
        assertEquals("https://checkout.perf.example.com", env.baseUrl());
        assertEquals("shop", env.k8sNamespace());
        assertEquals("perf-lab", env.k8sContext());
        assertEquals("https://checkout.perf.example.com/actuator/info", env.versionProbe().url());
        assertEquals("$.build.version", env.versionProbe().jsonPath());
        PerfsageProject.Scenario sc = p.scenarios().get(0);
        assertEquals("peak-500u", sc.name());
        assertEquals("perf/checkout.jmx", sc.plan());
        assertEquals("closed", sc.loadProfile().get("declared_model"));
        assertTrue(p.sha256().matches("[0-9a-f]{64}"));
    }

    @Test
    void loadsMinimalAndUnknownKeyFixtures() throws Exception {
        PerfsageProject minimal = PerfsageYamlLoader.load(fixture("valid/minimal.yaml"));
        assertEquals("checkout", minimal.project());
        assertTrue(minimal.slos().isEmpty());
        assertNull(minimal.revealUrl());

        PerfsageProject unknown = PerfsageYamlLoader.load(fixture("valid/unknown-keys.yaml"));
        assertEquals(1, unknown.slos().size());
        assertEquals("https://reveal.example.com", unknown.revealUrl());
    }

    @Test
    void rejectsEveryInvalidSpecFixtureNamingTheField() {
        assertInvalid("invalid/unsupported-version.yaml", "$.version");
        assertInvalid("invalid/percentile-without-method.yaml", "$.slos[0].percentile_method");
        assertInvalid("invalid/unknown-slo-metric.yaml", "$.slos[0].metric");
        assertInvalid("invalid/notify-url-in-url-env.yaml", "$.integrations.notify[0].url_env");
        assertInvalid("invalid/notify-inline-url.yaml", "$.integrations.notify[0]");
    }

    private static void assertInvalid(String rel, String path) {
        PerfsageConfigException e = assertThrows(PerfsageConfigException.class,
                () -> PerfsageYamlLoader.load(fixture(rel)));
        assertTrue(e.getMessage().contains(path), e.getMessage());
        assertTrue(e.getMessage().contains(".yaml"), "message names the file: " + e.getMessage());
    }

    @Test
    void rejectsOutOfRangeThresholdsAndMissingRequiredFields(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("perfsage.yaml");
        Files.writeString(f, "version: '0.1'\nproject: p\nslos:\n  - name: e\n    label: '*'\n    metric: error_rate_pct\n    threshold: 101\n    comparison: lte\n");
        PerfsageConfigException e = assertThrows(PerfsageConfigException.class, () -> PerfsageYamlLoader.load(f));
        assertTrue(e.getMessage().contains("$.slos[0].threshold"), e.getMessage());
        assertTrue(e.getMessage().contains("101"), e.getMessage());

        Files.writeString(f, "version: 0.1\nslos: []\n");
        e = assertThrows(PerfsageConfigException.class, () -> PerfsageYamlLoader.load(f));
        assertTrue(e.getMessage().contains("$.project"), e.getMessage());

        Files.writeString(f, "version: 0.1\nproject: p\nslos:\n  - name: a\n    label: '*'\n    metric: apdex\n    threshold: 2\n    comparison: gte\n");
        e = assertThrows(PerfsageConfigException.class, () -> PerfsageYamlLoader.load(f));
        assertTrue(e.getMessage().contains("$.slos[0].threshold"), e.getMessage());

        Files.writeString(f, "version: 0.1\nproject: p\nslos:\n  - name: a\n    label: '*'\n    metric: p99\n    threshold: 5\n    comparison: lte\n    percentile_method: linear\n    window: middle\n");
        e = assertThrows(PerfsageConfigException.class, () -> PerfsageYamlLoader.load(f));
        assertTrue(e.getMessage().contains("$.slos[0].window"), e.getMessage());
    }

    @Test
    void missingFileIsAnExplicitError(@TempDir Path dir) {
        Path f = dir.resolve("nope.yaml");
        PerfsageConfigException e = assertThrows(PerfsageConfigException.class, () -> PerfsageYamlLoader.load(f));
        assertTrue(e.getMessage().contains(f.toString()), e.getMessage());
    }
}
