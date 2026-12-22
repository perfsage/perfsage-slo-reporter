package com.perfsage.jmeter;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListenerSettingsTest {

    private static ListenerSettings resolve(Map<String, String> params, Properties props, Map<String, String> env) {
        return ListenerSettings.resolve(params, props, env, "/opt/jmeter");
    }

    @Test
    void defaultsAreOfflineWithTheLegacyReports() {
        ListenerSettings s = resolve(Map.of(), new Properties(), Map.of());
        assertNull(s.revealUrl(), "no Reveal URL means offline SLO-only mode");
        assertEquals(Set.of("json", "html", "markdown"), s.formats());
        assertEquals(Path.of(System.getProperty("user.dir")), s.outputDir());
        assertEquals("slo-report.json", s.outputFile());
        assertEquals(99, s.percentileThreshold());
        assertEquals(500.0, s.latencyThresholdMs());
        assertEquals(100.0, s.targetRps());
        assertEquals(Duration.ofSeconds(30), s.drainTimeout());
        assertFalse(s.honorAbort());
        assertTrue(s.sloEnabled());
        assertFalse(s.exitOnFailure());
        String pid = String.valueOf(ProcessHandle.current().pid());
        assertTrue(s.producer().matches("[A-Za-z0-9._-]+-" + pid + "-[a-z0-9]{4}"), s.producer());
        assertEquals(1L << 30, s.maxSpoolBytes());
    }

    @Test
    void defaultProducerIsUniquePerListenerSoReRunsAndTwoListenersNeverShareASequence() {
        Set<String> producers = new java.util.HashSet<>();
        for (int i = 0; i < 50; i++) {
            producers.add(resolve(Map.of(), new Properties(), Map.of()).producer());
        }
        assertTrue(producers.size() >= 49, producers.toString());
    }

    @Test
    void propertiesBeatParametersWhichBeatEnvironmentVariables() {
        Map<String, String> params = Map.of("revealUrl", "http://param:1", "environment", "param-env");
        Map<String, String> env = Map.of("REVEAL_URL", "http://env:1", "PERFSAGE_ENVIRONMENT", "env-env",
                "PERFSAGE_SCENARIO", "env-scenario");
        assertEquals("http://param:1", resolve(params, new Properties(), env).revealUrl());
        assertEquals("http://env:1", resolve(Map.of(), new Properties(), env).revealUrl());
        Properties props = new Properties();
        props.setProperty("reveal.url", "http://prop:1");
        props.setProperty("perfsage.environment", "prop-env");
        ListenerSettings s = resolve(params, props, env);
        assertEquals("http://prop:1", s.revealUrl());
        assertEquals("prop-env", s.environment());
        assertEquals("env-scenario", s.scenario());
    }

    @Test
    void tokensComeOnlyFromPropertiesOrEnvironmentAndAreNeverPrinted() {
        Map<String, String> params = new HashMap<>();
        params.put("revealToken", "param-token");
        ListenerSettings fromParam = resolve(params, new Properties(), Map.of());
        assertNull(fromParam.revealToken(), "listener parameters are saved in the .jmx, so they never carry tokens");

        ListenerSettings fromEnv = resolve(Map.of(), new Properties(), Map.of("REVEAL_TOKEN", "env-secret",
                "SIGNALPILOT_TOKEN", "sp-secret"));
        assertEquals("env-secret", fromEnv.revealToken());
        assertEquals("sp-secret", fromEnv.signalPilotToken());
        assertFalse(fromEnv.toString().contains("env-secret"), fromEnv.toString());
        assertFalse(fromEnv.toString().contains("sp-secret"), fromEnv.toString());

        Properties props = new Properties();
        props.setProperty("reveal.token", "prop-secret");
        assertEquals("prop-secret", resolve(Map.of(), props, Map.of("REVEAL_TOKEN", "env-secret")).revealToken());
    }

    @Test
    void legacySloPropertiesControlFormatsDirectoryAndExitCode() {
        Properties props = new Properties();
        props.setProperty("perfsage.slo.report.format", "html,json");
        props.setProperty("perfsage.slo.report.dir", "${JMETER_HOME}/reports");
        props.setProperty("perfsage.slo.exit.on.failure", "true");
        ListenerSettings s = resolve(Map.of("generatePdf", "true"), props, Map.of());
        assertEquals(Set.of("html", "json"), s.formats());
        assertEquals(Path.of("/opt/jmeter/reports"), s.outputDir());
        assertTrue(s.exitOnFailure());
        assertTrue(s.legacy().rules().isEmpty());
    }

    @Test
    void invalidValuesFailWithTheNameAndValue() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> resolve(Map.of("targetRps", "fast"), new Properties(), Map.of()));
        assertTrue(e.getMessage().contains("targetRps") && e.getMessage().contains("fast"), e.getMessage());

        Properties props = new Properties();
        props.setProperty("perfsage.slo.report.dir", "${NO_SUCH_VARIABLE_XYZ}/r");
        IllegalArgumentException dir = assertThrows(IllegalArgumentException.class,
                () -> resolve(Map.of(), props, Map.of()));
        assertTrue(dir.getMessage().contains("NO_SUCH_VARIABLE_XYZ"), dir.getMessage());

        IllegalArgumentException abort = assertThrows(IllegalArgumentException.class,
                () -> resolve(Map.of("honorAbort", "maybe"), new Properties(), Map.of()));
        assertTrue(abort.getMessage().contains("honorAbort"), abort.getMessage());
    }

    @Test
    void blankParametersFallBackToDefaults() {
        ListenerSettings s = resolve(Map.of("targetRps", " ", "revealUrl", "", "drainTimeoutSeconds", "5",
                "spoolDir", "/tmp/sp"), new Properties(), Map.of());
        assertEquals(100.0, s.targetRps());
        assertNull(s.revealUrl());
        assertEquals(Duration.ofSeconds(5), s.drainTimeout());
        assertEquals(Path.of("/tmp/sp"), s.spoolDir());
    }

    @Test
    void aSpoolLimitThatOverflowsIsRejected() {
        Properties props = new Properties();
        props.setProperty("reveal.spool.maxMb", "9000000000000");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> resolve(Map.of(), props, Map.of()));
        assertTrue(e.getMessage().contains("reveal.spool.maxMb") && e.getMessage().contains("9000000000000"), e.getMessage());
    }

}
