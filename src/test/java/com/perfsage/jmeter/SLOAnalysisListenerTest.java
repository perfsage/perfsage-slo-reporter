package com.perfsage.jmeter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.perfsage.jmeter.reveal.RevealStub;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.visualizers.backend.BackendListenerClient;
import org.apache.jmeter.visualizers.backend.BackendListenerContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SLOAnalysisListenerTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long T0 = 1_797_948_000_000L;
    private RevealStub stub;

    @AfterEach
    void stopStub() {
        if (stub != null) {
            stub.stop();
        }
    }

    private static List<SampleResult> samples(int n) {
        List<SampleResult> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            SampleResult sr = new SampleResult();
            sr.setSampleLabel(i % 2 == 0 ? "GET /a" : "GET /b");
            sr.setStampAndTime(T0 + i * 10L, 20 + i % 30);
            sr.setSuccessful(i % 100 != 7);
            sr.setResponseCode(i % 100 != 7 ? "200" : "500");
            sr.setResponseMessage(i % 100 != 7 ? "OK" : "Internal Server Error");
            sr.setThreadName("tg 1-" + (i % 4));
            sr.setAllThreads(4);
            out.add(sr);
        }
        return out;
    }

    private static Map<String, String> params(Path out) {
        Map<String, String> p = new HashMap<>();
        for (var e : new SLOAnalysisListener().getDefaultParameters().getArgumentsAsMap().entrySet()) {
            p.put(e.getKey(), e.getValue());
        }
        p.put("outputDir", out.toString());
        return p;
    }

    private static void run(SLOAnalysisListener l, Map<String, String> params, Properties props,
                            List<SampleResult> samples) throws Exception {
        BackendListenerContext ctx = new BackendListenerContext(params);
        l.setupTest(ctx, props, Map.of(), null);
        for (int i = 0; i < samples.size(); i += 100) {
            l.handleSampleResults(samples.subList(i, Math.min(samples.size(), i + 100)), ctx);
        }
        l.teardownTest(ctx);
    }

    @Test
    void revealListenerIsTheSameBackendListenerUnderItsNewName() {
        assertTrue(new RevealListener() instanceof BackendListenerClient);
        assertEquals(new SLOAnalysisListener().getDefaultParameters().getArgumentsAsMap(),
                new RevealListener().getDefaultParameters().getArgumentsAsMap());
    }

    @Test
    void generatorIsTheRemoteInjectorInDistributedModeAndTheProducerOtherwise() {
        assertEquals("10.0.0.5:1099", SLOAnalysisListener.generatorOf("10.0.0.5:1099-shoppers 1-1", "ctl-1"));
        assertEquals("inj-a.example.com:1200",
                SLOAnalysisListener.generatorOf("inj-a.example.com:1200-Thread Group 2-17", "ctl-1"));
        assertEquals("ctl-1", SLOAnalysisListener.generatorOf("shoppers 1-1", "ctl-1"));
        assertEquals("ctl-1", SLOAnalysisListener.generatorOf(null, "ctl-1"));
    }

    @Test
    void offlineByDefaultWritesTheLegacyReports(@TempDir Path dir) throws Exception {
        SLOAnalysisListener l = new SLOAnalysisListener();
        run(l, params(dir), new Properties(), samples(1_000));

        JsonNode report = JSON.readTree(dir.resolve("slo-report.json").toFile());
        assertEquals(1_000, report.get("totalSamples").asLong());
        assertEquals(10, report.get("totalErrors").asLong());
        List<String> ids = new ArrayList<>();
        report.get("sloEvaluations").forEach(e -> ids.add(e.get("sloId").asText()));
        assertEquals(List.of("p99_latency:GET /a", "p99_latency:GET /b", "throughput:rps", "availability:success_rate"), ids);
        assertEquals("listener parameters", report.at("/run/sloSource").asText());
        assertFalse(report.has("reveal"), "no Reveal section in offline mode");
        assertTrue(Files.exists(dir.resolve("slo-report.html")));
        assertTrue(Files.exists(dir.resolve("slo-report.md")));
        assertFalse(Files.exists(dir.resolve("slo-report.pdf")));
    }

    @Test
    void livePushDeliversEverySampleOnceAndRecordsTheReport(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        Properties props = new Properties();
        props.setProperty("reveal.url", stub.url());
        props.setProperty("reveal.token", "listener-secret");
        props.setProperty("reveal.runId", "run-listener");
        props.setProperty("reveal.producer", "inj-a");
        props.setProperty("reveal.spoolDir", dir.resolve("spool").toString());
        SLOAnalysisListener l = new SLOAnalysisListener();
        run(l, params(dir), props, samples(2_500));

        String live = stub.onlyLiveId();
        Set<String> keys = new HashSet<>();
        for (String line : stub.records(live)) {
            JsonNode r = JSON.readTree(line);
            assertTrue(keys.add(r.get("t").asLong() + "|" + r.get("l").asText()), "duplicate " + line);
            assertEquals("inj-a", r.get("g").asText());
        }
        assertEquals(2_500, keys.size());
        assertEquals("run-listener", stub.runContexts.get(live).get("run_id").asText());
        assertEquals("jmeter", stub.runContexts.get(live).at("/generator/tool").asText());
        assertTrue(stub.authHeaders.stream().allMatch("Bearer listener-secret"::equals));

        JsonNode report = JSON.readTree(dir.resolve("slo-report.json").toFile());
        assertEquals("rpt-" + live, report.at("/reveal/reportId").asText());
        assertTrue(report.at("/reveal/drained").asBoolean());
        assertEquals(2_500, report.at("/reveal/recordsOffered").asLong());
        assertEquals("run-listener", report.at("/run/runId").asText());
        assertFalse(Files.readString(dir.resolve("slo-report.json")).contains("listener-secret"));
    }

    @Test
    void perfsageYamlSlosDriveTheVerdictAndExitOnFailure(@TempDir Path dir) throws Exception {
        Path yaml = dir.resolve("perfsage.yaml");
        Files.writeString(yaml, """
                version: "0.1"
                project: demo
                environments:
                  - name: lab
                    base_url: http://localhost:1
                slos:
                  - name: a-p95
                    label: GET /a
                    metric: p95
                    threshold: 10
                    comparison: lte
                    percentile_method: linear
                    window: full
                  - name: errors
                    label: "*"
                    metric: error_rate_pct
                    threshold: 5
                    comparison: lte
                """);
        Map<String, String> params = params(dir);
        params.put("perfsageYaml", yaml.toString());
        Properties props = new Properties();
        props.setProperty("perfsage.slo.exit.on.failure", "true");
        List<String> exits = new CopyOnWriteArrayList<>();
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.exitHandler = exits::add;
        run(l, params, props, samples(400));

        JsonNode report = JSON.readTree(dir.resolve("slo-report.json").toFile());
        List<String> ids = new ArrayList<>();
        report.get("sloEvaluations").forEach(e -> ids.add(e.get("sloId").asText()));
        assertEquals(List.of("a-p95", "errors"), ids);
        assertEquals("linear", report.at("/sloEvaluations/0/percentileMethod").asText());
        assertFalse(report.at("/sloEvaluations/0/passed").asBoolean());
        assertTrue(report.at("/sloEvaluations/1/passed").asBoolean());
        assertEquals("demo", report.at("/run/project").asText());
        assertEquals("lab", report.at("/run/environment").asText());
        assertEquals(1, exits.size(), "exit.on.failure requests a non-zero exit when an SLO fails");
        assertTrue(exits.get(0).contains("a-p95"), exits.get(0));
    }

    @Test
    void invalidConfigurationFailsSetupAndRequestsAFailingExitStatus(@TempDir Path dir) {
        Properties props = new Properties();
        props.setProperty("perfsage.slo.bad.threshold", "abc");
        List<String> exits = new CopyOnWriteArrayList<>();
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.exitHandler = exits::add;
        BackendListenerContext ctx = new BackendListenerContext(params(dir));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> l.setupTest(ctx, props, Map.of(), null));
        assertTrue(e.getMessage().contains("perfsage.slo.bad.threshold=abc"), e.getMessage());
        assertEquals(1, exits.size(), "JMeter skips the test when setup fails, so the exit status must say so");
        assertTrue(exits.get(0).contains("perfsage.slo.bad.threshold=abc"), exits.get(0));
    }

    @Test
    void abortFromRevealStopsTheTestOnlyWhenEnabled(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.abortAfterFrames = 0;
        Properties props = new Properties();
        props.setProperty("reveal.url", stub.url());
        props.setProperty("reveal.runId", "run-abort");
        props.setProperty("reveal.spoolDir", dir.resolve("spool").toString());
        Map<String, String> params = params(dir);
        params.put("honorAbort", "true");
        List<String> stops = new CopyOnWriteArrayList<>();
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.stopTestHandler = stops::add;
        run(l, params, props, samples(300));
        assertEquals(List.of("p99 breached"), stops);
        assertTrue(JSON.readTree(dir.resolve("slo-report.json").toFile()).at("/reveal/abortRequested").asBoolean());
    }

    @Test
    void abortOnAnRmiControllerWarnsInsteadOfPretendingToStop(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.abortAfterFrames = 0;
        Properties props = new Properties();
        props.setProperty("reveal.url", stub.url());
        props.setProperty("reveal.runId", "run-abort-rmi");
        props.setProperty("reveal.spoolDir", dir.resolve("spool").toString());
        props.setProperty("reveal.honorAbort", "true");
        List<SampleResult> remote = samples(300);
        remote.forEach(sr -> sr.setThreadName("10.0.0.5:1099-" + sr.getThreadName()));
        List<String> stops = new CopyOnWriteArrayList<>();
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.stopTestHandler = stops::add;
        run(l, params(dir), props, remote);
        assertEquals(List.of(), stops, "StandardJMeterEngine.stopEngine() does nothing on an RMI controller");
        assertTrue(JSON.readTree(dir.resolve("slo-report.json").toFile()).at("/reveal/abortRequested").asBoolean());
    }

    @Test
    void signalPilotWithoutANamespaceFailsBeforeAnythingIsStarted(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        Properties props = new Properties();
        props.setProperty("reveal.url", stub.url());
        props.setProperty("reveal.runId", "run-sp-ns");
        props.setProperty("reveal.spoolDir", dir.resolve("spool").toString());
        props.setProperty("signalpilot.url", "http://127.0.0.1:9");
        List<String> exits = new CopyOnWriteArrayList<>();
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.exitHandler = exits::add;
        BackendListenerContext ctx = new BackendListenerContext(params(dir));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> l.setupTest(ctx, props, Map.of(), null));
        assertTrue(e.getMessage().contains("signalpilot.namespace"), e.getMessage());
        Thread.sleep(1_500);
        assertTrue(stub.runContexts.isEmpty(), "no live run is created when setup fails");
        assertFalse(Files.exists(dir.resolve("spool").resolve("run-sp-ns")), "no spool is left behind");
        assertEquals(1, exits.size());
    }

    @Test
    void anInvalidSignalPilotUrlFailsBeforeTheSpoolIsCreated(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        Properties props = new Properties();
        props.setProperty("reveal.url", stub.url());
        props.setProperty("reveal.runId", "run-sp-url");
        props.setProperty("reveal.spoolDir", dir.resolve("spool").toString());
        props.setProperty("signalpilot.url", "sp:9000");
        props.setProperty("signalpilot.namespace", "shop");
        SLOAnalysisListener l = new SLOAnalysisListener();
        l.exitHandler = m -> { };
        BackendListenerContext ctx = new BackendListenerContext(params(dir));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> l.setupTest(ctx, props, Map.of(), null));
        assertTrue(e.getMessage().contains("http:// or https://"), e.getMessage());
        assertFalse(Files.exists(dir.resolve("spool").resolve("run-sp-url")), "no spool is left behind");
        assertTrue(stub.runContexts.isEmpty());
    }
}
