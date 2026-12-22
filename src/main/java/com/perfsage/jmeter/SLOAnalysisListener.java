package com.perfsage.jmeter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.perfsage.jmeter.config.PerfsageProject;
import com.perfsage.jmeter.config.PerfsageYamlLoader;
import com.perfsage.jmeter.report.HintCatalog;
import com.perfsage.jmeter.report.HtmlReportGenerator;
import com.perfsage.jmeter.report.MarkdownReportGenerator;
import com.perfsage.jmeter.report.PdfReportGenerator;
import com.perfsage.jmeter.reveal.CiEnvironment;
import com.perfsage.jmeter.reveal.FrameSpool;
import com.perfsage.jmeter.reveal.IngestRecord;
import com.perfsage.jmeter.reveal.JmxPlanInspector;
import com.perfsage.jmeter.reveal.LivePublisher;
import com.perfsage.jmeter.reveal.PlanInfo;
import com.perfsage.jmeter.reveal.RevealClient;
import com.perfsage.jmeter.reveal.RunContextBuilder;
import com.perfsage.jmeter.reveal.SignalPilotClient;
import com.perfsage.jmeter.reveal.Ulid;
import com.perfsage.jmeter.reveal.VersionProbe;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.stats.RunWindow;
import com.perfsage.jmeter.stats.StreamingAggregator;
import org.apache.jmeter.JMeter;
import org.apache.jmeter.assertions.AssertionResult;
import org.apache.jmeter.config.Arguments;
import org.apache.jmeter.engine.StandardJMeterEngine;
import org.apache.jmeter.samplers.SampleResult;
import org.apache.jmeter.services.FileServer;
import org.apache.jmeter.util.JMeterUtils;
import org.apache.jmeter.visualizers.backend.BackendListenerClient;
import org.apache.jmeter.visualizers.backend.BackendListenerContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.CodeSource;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reveal Listener for JMeter (formerly PerfSage SLO Reporter), a JMeter Backend Listener.
 * <ul>
 *   <li>Aggregates samples in bounded memory (no per-sample lists) and evaluates SLOs from
 *       {@code perfsage.yaml}, the {@code perfsage.slo.*} properties or the listener parameters at
 *       {@link #teardownTest(BackendListenerContext)}, writing JSON plus optional HTML / Markdown / PDF.</li>
 *   <li>When a Reveal URL is set, streams every sample to a Reveal live run (gzip NDJSON frames once per
 *       second, spooled to disk while Reveal is unreachable) and finishes the run at the end.</li>
 *   <li>When a SignalPilot URL is set, tells SignalPilot when the load test starts and ends.</li>
 * </ul>
 * Without a Reveal URL the listener works offline exactly like SLO Reporter 0.1. Hints use
 * {@link HintCatalog} only; no LLM calls.
 */
public class SLOAnalysisListener implements BackendListenerClient {

    private static final Logger LOG = LoggerFactory.getLogger(SLOAnalysisListener.class);
    private static final String DEFAULT_OUTPUT_DIR = System.getProperty("user.dir");
    private static final String DEFAULT_OUTPUT_FILE = ListenerSettings.DEFAULT_OUTPUT_FILE;
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);
    private static final AtomicBoolean EXIT_HOOK_INSTALLED = new AtomicBoolean();
    private static final Pattern DISTRIBUTED_PREFIX = Pattern.compile("^([^\\s]+?:\\d{1,5})-");
    static final String PERCENTILE_NOTE = "Full-window percentiles are exact below 65.5 s (nearest-rank and linear "
            + "on per-millisecond counts; ddsketch identical to Reveal). Steady-state percentiles that exclude warmup use "
            + "merged 0.5 % sketches: exact rank, value within 0.5 %, window boundary resolved to the time-cell width.";

    private final ObjectMapper objectMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** Called with the reason when Reveal asks to stop the test and honorAbort is on. */
    Consumer<String> stopTestHandler = reason -> StandardJMeterEngine.stopEngine();
    /** Called with a summary when an SLO fails and perfsage.slo.exit.on.failure=true. */
    Consumer<String> exitHandler = SLOAnalysisListener::exitWithFailureStatus;

    private ListenerSettings settings;
    private StreamingAggregator aggregator;
    private PerfsageProject project;
    private PerfsageProject.Environment environment;
    private List<SloDefinition> declaredSlos;
    private String sloSource;
    private String runId;
    private String projectName;
    private String scenarioName;
    private String revealUrl;
    private volatile LivePublisher publisher;
    private String producer;
    private PerfsageProject.VersionProbeSpec probe;
    private String releaseAtStart;
    private SignalPilotClient signalPilot;
    private String signalPilotRunId;
    private String signalPilotError;
    /** Samples carry JMeter's remote {@code host:port-} prefix, so this listener runs on an RMI controller. */
    private volatile boolean remoteSamplesSeen;

    @Override
    public Arguments getDefaultParameters() {
        Arguments args = new Arguments();
        args.addArgument("outputDir", DEFAULT_OUTPUT_DIR);
        args.addArgument("outputFile", DEFAULT_OUTPUT_FILE);
        args.addArgument("targetRps", "100");
        args.addArgument("generateHtml", "true");
        args.addArgument("generateMarkdown", "true");
        args.addArgument("generatePdf", "false");
        args.addArgument("percentileThreshold", "99");
        args.addArgument("analysisWindowSeconds", "60");
        args.addArgument("latencyThresholdMs", "500");
        args.addArgument("successRateTargetPercent", "99");
        args.addArgument("apdexThresholdMs", "500");
        args.addArgument("perfsageYaml", "");
        args.addArgument("environment", "");
        args.addArgument("scenario", "");
        args.addArgument("revealUrl", "");
        args.addArgument("honorAbort", "false");
        args.addArgument("drainTimeoutSeconds", "30");
        args.addArgument("spoolDir", "");
        args.addArgument("signalPilotUrl", "");
        return args;
    }

    @Override
    public void setupTest(BackendListenerContext context) throws Exception {
        Properties props = JMeterUtils.getJMeterProperties();
        setupTest(context, props != null ? props : new Properties(), System.getenv(), currentPlan());
    }

    private static Path currentPlan() {
        FileServer fs = FileServer.getFileServer();
        String script = fs.getScriptName();
        if (script == null || script.isBlank()) {
            return null;
        }
        Path p = Paths.get(script);
        return p.isAbsolute() ? p : Paths.get(fs.getBaseDir()).resolve(p);
    }

    /**
     * JMeter does not run the test when a listener's setup fails, yet still exits with status 0 and
     * prints nothing on the console, so a failure is reported here and turns into exit status 1.
     */
    void setupTest(BackendListenerContext context, Properties props, Map<String, String> env, Path plan)
            throws IOException {
        try {
            configure(context, props, env, plan);
        } catch (IOException | RuntimeException e) {
            abandonPublisher();
            error("Listener setup failed, so JMeter will not run the test: " + e.getMessage());
            exitHandler.accept("listener setup failed: " + e.getMessage());
            throw e;
        }
    }

    /** Stops a publisher whose test never ran; removes its spool when no frame was written. */
    private void abandonPublisher() {
        if (publisher == null) {
            return;
        }
        LivePublisher.Result r = publisher.finish(Duration.ZERO);
        publisher = null;
        if (r.spoolDir() != null && r.stats().framesSealed() == 0) {
            try {
                FrameSpool.open(r.spoolDir()).deleteAll();
            } catch (IOException e) {
                warn("Could not remove the empty spool " + r.spoolDir() + ": " + e.getMessage());
            }
        }
    }

    private void configure(BackendListenerContext context, Properties props, Map<String, String> env, Path plan)
            throws IOException {
        abandonPublisher();
        remoteSamplesSeen = false;
        signalPilot = null;
        signalPilotRunId = null;
        signalPilotError = null;
        settings = ListenerSettings.resolve(parameters(context), props, env, jmeterHomeOrNull());
        aggregator = new StreamingAggregator();
        if (context.containsParameter("analysisWindowSeconds")
                && !"60".equals(context.getParameter("analysisWindowSeconds", "60").trim())) {
            warn("analysisWindowSeconds is deprecated and ignored: throughput is now samples / run duration");
        }

        project = loadProject(settings, plan);
        environment = resolveEnvironment(project, settings);
        PerfsageProject.Scenario scenario = resolveScenario(project, settings, plan);
        projectName = firstNonBlank(project != null ? project.project() : null, settings.project(),
                plan != null ? stem(plan) : null, "jmeter");
        scenarioName = scenario != null ? scenario.name() : settings.scenario();

        if (project != null && !project.slos().isEmpty()) {
            declaredSlos = project.slos();
            sloSource = "perfsage.yaml (" + project.file() + ")";
        } else if (!settings.legacy().rules().isEmpty()) {
            declaredSlos = settings.legacy().rules();
            sloSource = SloReportBuilder.SOURCE_PROPERTIES;
        } else {
            declaredSlos = null;
            sloSource = SloReportBuilder.SOURCE_PARAMETERS;
        }

        boolean mintedRunId = settings.runId() == null;
        runId = mintedRunId ? Ulid.next() : settings.runId();
        producer = settings.producer();
        revealUrl = firstNonBlank(settings.revealUrl(), project != null ? project.revealUrl() : null);

        probe = environment != null ? environment.versionProbe() : null;
        if (settings.versionProbeUrl() != null) {
            probe = new PerfsageProject.VersionProbeSpec(settings.versionProbeUrl(),
                    firstNonBlank(settings.versionProbeJsonPath(), "$.version"));
        }

        say("Reveal Listener for JMeter " + listenerVersion() + " initialized (run " + runId + ", producer " + producer + ")");
        say("Output: " + settings.outputDir().resolve(settings.outputFile()) + " " + settings.formats());
        say("SLO source: " + (settings.sloEnabled() ? sloSource : "disabled (perfsage.slo.enabled=false)"));
        if (sloSource.equals(SloReportBuilder.SOURCE_PARAMETERS)) {
            say("Latency budget (p" + settings.percentileThreshold() + "): " + settings.latencyThresholdMs()
                    + " ms, target RPS: " + settings.targetRps() + ", success rate: " + settings.successRateTargetPercent() + " %");
        }

        if (settings.signalPilotUrl() != null && signalPilotNamespace() == null) {
            throw new IllegalArgumentException("signalpilot.url is set but no Kubernetes namespace is known: set "
                    + "environments[].k8s.namespace or integrations.signalpilot.namespace in perfsage.yaml, or -Jsignalpilot.namespace");
        }
        // Clients validate their URLs; build them before anything is started or written.
        RevealClient revealClient = revealUrl != null
                ? new RevealClient(revealUrl, settings.revealToken(), Duration.ofSeconds(10)) : null;
        if (settings.signalPilotUrl() != null) {
            signalPilot = new SignalPilotClient(settings.signalPilotUrl(), settings.signalPilotToken(), Duration.ofSeconds(10));
        }
        releaseAtStart = probeRelease("start");
        Map<String, Object> runContext = null;
        if (revealUrl != null || settings.signalPilotUrl() != null) {
            runContext = buildRunContext(plan, props, env, scenario);
        }
        if (revealClient != null) {
            startLivePush(revealClient, runContext, mintedRunId);
        } else {
            say("Live push: off (no Reveal URL); offline SLO-only mode");
        }
        if (settings.signalPilotUrl() != null) {
            startSignalPilot(runContext);
        }
    }

    private static Map<String, String> parameters(BackendListenerContext context) {
        Map<String, String> out = new HashMap<>();
        for (Iterator<String> it = context.getParameterNamesIterator(); it.hasNext(); ) {
            String name = it.next();
            out.put(name, context.getParameter(name));
        }
        return out;
    }

    private static PerfsageProject loadProject(ListenerSettings s, Path plan) {
        if (s.perfsageYaml() != null) {
            Path p = Paths.get(s.perfsageYaml());
            if (!p.isAbsolute() && plan != null && plan.getParent() != null) {
                p = plan.getParent().resolve(p);
            }
            if (!Files.isRegularFile(p)) {
                throw new IllegalArgumentException("perfsage.yaml not found at " + p.toAbsolutePath()
                        + " (from perfsageYaml / -Jperfsage.yaml / PERFSAGE_YAML)");
            }
            return PerfsageYamlLoader.load(p);
        }
        if (plan != null && plan.getParent() != null) {
            Path candidate = plan.getParent().resolve("perfsage.yaml");
            if (Files.isRegularFile(candidate)) {
                return PerfsageYamlLoader.load(candidate);
            }
        }
        return null;
    }

    private static PerfsageProject.Environment resolveEnvironment(PerfsageProject project, ListenerSettings s) {
        if (project == null) {
            return null;
        }
        if (s.environment() != null) {
            return project.environment(s.environment());
        }
        return project.environments().size() == 1 ? project.environments().get(0) : null;
    }

    private static PerfsageProject.Scenario resolveScenario(PerfsageProject project, ListenerSettings s, Path plan) {
        if (project == null) {
            return null;
        }
        if (s.scenario() != null) {
            return project.scenarios().stream().anyMatch(sc -> sc.name().equals(s.scenario()))
                    ? project.scenario(s.scenario()) : null;
        }
        if (plan == null) {
            return null;
        }
        List<PerfsageProject.Scenario> matches = project.scenarios().stream()
                .filter(sc -> sc.plan() != null && Paths.get(sc.plan()).getFileName().equals(plan.getFileName()))
                .toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private Map<String, Object> buildRunContext(Path plan, Properties props, Map<String, String> env,
                                                PerfsageProject.Scenario scenario) {
        PlanInfo planInfo = null;
        if (plan != null && Files.isRegularFile(plan)) {
            try {
                planInfo = JmxPlanInspector.inspect(plan, props::getProperty);
            } catch (IOException | IllegalArgumentException e) {
                warn("Could not read thread-group settings from " + plan + ": " + e.getMessage());
            }
        }
        CiEnvironment ci = CiEnvironment.detect(env);
        RunContextBuilder b = new RunContextBuilder(runId, projectName);
        if (scenarioName != null) {
            b.scenario(scenarioName, settings.scenario() != null ? "flag" : "manual");
        }
        if (environment != null) {
            b.environment(environment.name(), settings.environment() != null ? "flag" : "manual");
        } else if (settings.environment() != null) {
            b.environment(settings.environment(), "flag");
        }
        b.release(RunContextBuilder.Release.resolve(settings.releaseVersion(), releaseAtStart, ci));
        String namespace = signalPilotNamespace();
        b.sut(environment != null && environment.baseUrl() != null ? List.of(environment.baseUrl()) : List.of(),
                environment != null ? environment.k8sContext() : null, namespace,
                environment != null ? environment.k8sWorkloads() : List.of());
        b.generator(JMeterUtils.getJMeterVersion(), planInfo != null ? planInfo.planHash() : null, producer,
                Runtime.getRuntime().availableProcessors(), totalMemoryMb(),
                System.getProperty("os.name") + " " + System.getProperty("os.arch"));
        b.loadProfile(scenario != null ? scenario.loadProfile() : null, planInfo);
        b.ci(ci);
        b.windowStart(Instant.now());
        if (project != null) {
            b.sloRef("sha256:" + project.sha256());
        }
        b.tags(Map.of("producer", producer, "listener", "reveal-listener-jmeter/" + listenerVersion()));
        return b.build();
    }

    private String signalPilotNamespace() {
        return firstNonBlank(settings.signalPilotNamespace(), environment != null ? environment.k8sNamespace() : null,
                project != null ? project.signalPilotNamespace() : null);
    }

    private void startLivePush(RevealClient client, Map<String, Object> runContext, boolean mintedRunId)
            throws IOException {
        Path spoolRoot = settings.spoolDir();
        Files.createDirectories(spoolRoot);
        warnAboutLeftoverSpools(spoolRoot);
        LivePublisher.Options options = LivePublisher.Options.defaults(settings.honorAbort(), settings.maxSpoolBytes());
        byte[] runContextJson = objectMapper.writeValueAsBytes(runContext);
        FrameSpool spool = FrameSpool.create(spoolRoot, revealUrl, runId, producer, runContextJson);
        publisher = new LivePublisher(client, spool, producer, options, this::onAbort);
        publisher.start();
        say("Live push: " + VersionProbe.redact(revealUrl) + " (token " + (settings.revealToken() == null ? "unset" : "set")
                + ", honorAbort=" + settings.honorAbort() + ", spool " + spool.dir() + ")");
        if (mintedRunId) {
            say("Several independent JMeter processes? Give each the same -Jreveal.runId=<id> to share one Reveal run "
                    + "(RMI distributed tests need nothing extra: this listener runs on the controller)");
        }
    }

    /** Best effort: a spool that disappears or cannot be read while scanning is skipped with a warning. */
    private static void warnAboutLeftoverSpools(Path spoolRoot) {
        List<Path> spools;
        try {
            spools = FrameSpool.findAll(spoolRoot);
        } catch (IOException e) {
            warn("Could not scan " + spoolRoot + " for undelivered frames: " + e.getMessage());
            return;
        }
        for (Path leftover : spools) {
            try {
                if (FrameSpool.inUse(leftover)) {
                    continue;
                }
                if (FrameSpool.recordsLostRun(leftover)) {
                    warn("Frames from an earlier run are in " + leftover + ", but Reveal lost that run after acknowledging "
                            + "frames, so they cannot complete it; save what you need and delete the directory");
                } else {
                    warn("Undelivered frames from an earlier run are in " + leftover + "; send them with: "
                            + replayCommand(leftover));
                }
            } catch (IOException e) {
                warn("Could not check spool " + leftover + ": " + e.getMessage());
            }
        }
    }

    private void onAbort(String reason) {
        if (remoteSamplesSeen) {
            warn("Reveal asked to stop the test: " + reason + " (honorAbort=true), but this listener runs on the RMI "
                    + "controller, where JMeter has no engine to stop; stop the injectors with bin/stoptest.sh or Ctrl+C");
            return;
        }
        warn("Reveal asked to stop the test: " + reason + " (honorAbort=true); stopping JMeter");
        stopTestHandler.accept(reason);
    }

    private void startSignalPilot(Map<String, Object> runContext) {
        try {
            signalPilotRunId = signalPilot.start(runContext);
            say("SignalPilot: load-test run " + signalPilotRunId + " started at " + VersionProbe.redact(settings.signalPilotUrl()));
        } catch (IOException e) {
            signalPilotError = "start failed: " + e.getMessage();
            error("SignalPilot " + signalPilotError + "; the test continues without server-side analysis");
        }
    }

    private String probeRelease(String when) {
        if (probe == null) {
            return null;
        }
        try {
            String v = VersionProbe.fetch(probe.url(), probe.jsonPath(), PROBE_TIMEOUT);
            say("Release at " + when + ": " + v);
            return v;
        } catch (IOException | IllegalArgumentException e) {
            warn("Version probe at " + when + " failed: " + e.getMessage());
            return null;
        }
    }

    @Override
    public void handleSampleResults(List<SampleResult> sampleResults, BackendListenerContext context) {
        LivePublisher pub = publisher;
        for (SampleResult sr : sampleResults) {
            boolean success = sr.isSuccessful();
            String failure = success ? null : failureMessage(sr);
            aggregator.add(sr.getSampleLabel(), sr.getStartTime(), sr.getTime(), success, failure);
            if (pub != null) {
                String generator = generatorOf(sr.getThreadName(), producer);
                if (!remoteSamplesSeen && !generator.equals(producer)) {
                    remoteSamplesSeen = true;
                }
                pub.offer(new IngestRecord(sr.getStartTime(), sr.getTime(), sr.getSampleLabel(), success,
                        sr.getResponseCode(), failure, sr.getBytesAsLong(), sr.getSentBytes(), sr.getAllThreads(),
                        sr.getThreadName(), generator, sr.getLatency(), sr.getConnectTime()));
            }
        }
    }

    /**
     * Load generator of a sample: in RMI distributed mode the listener runs on the controller and JMeter
     * prefixes thread names with the injector ({@code host:port-}); otherwise this process's producer id.
     */
    static String generatorOf(String threadName, String producer) {
        if (threadName != null) {
            Matcher m = DISTRIBUTED_PREFIX.matcher(threadName);
            if (m.find()) {
                return m.group(1);
            }
        }
        return producer;
    }

    /** First failed assertion message, otherwise the response message. */
    private static String failureMessage(SampleResult sr) {
        for (AssertionResult a : sr.getAssertionResults()) {
            if ((a.isFailure() || a.isError()) && a.getFailureMessage() != null && !a.getFailureMessage().isBlank()) {
                return a.getFailureMessage();
            }
        }
        return sr.getResponseMessage();
    }

    @Override
    public void teardownTest(BackendListenerContext context) {
        say("Starting SLO analysis...");
        RunWindow window = aggregator.window();
        Instant end = window.endMs() > 0 ? Instant.ofEpochMilli(window.endMs()) : Instant.now();

        SLOAnalysisResult.RevealInfo revealInfo = null;
        LivePublisher pub = publisher;
        publisher = null;
        if (pub != null) {
            LivePublisher.Result r = pub.finish(settings.drainTimeout());
            LivePublisher.Stats st = r.stats();
            revealInfo = new SLOAnalysisResult.RevealInfo(VersionProbe.redact(revealUrl), r.liveRunId(), r.reportId(),
                    r.drained(), r.error(), st.recordsOffered(), st.recordsDropped(), st.framesSent(), st.retries(),
                    st.throttled(), st.maxFramesPending(), st.abortRequested(), st.abortReason(),
                    r.spoolDir() != null ? r.spoolDir().toString() : null);
            if (r.drained()) {
                say("Reveal: " + st.recordsOffered() + " samples in " + st.framesSent() + " frames, report " + r.reportId()
                        + (st.retries() > 0 ? " (" + st.retries() + " retries, " + st.throttled() + " throttled)" : ""));
            } else {
                error("Reveal live push did not finish: " + r.error() + ". Frames are kept in " + r.spoolDir()
                        + (r.replayable() ? "; send them with: " + replayCommand(r.spoolDir())
                        : "; they cannot complete that run, so save what you need and delete the directory"));
            }
            if (r.warning() != null) {
                warn(r.warning());
            }
            if (st.recordsDropped() > 0) {
                warn(st.recordsDropped() + " samples were not sent to Reveal (buffer or spool limit): " + st.lastError());
            }
        }
        String releaseAtEnd = probeRelease("end");
        if (releaseAtStart != null && releaseAtEnd != null && !releaseAtStart.equals(releaseAtEnd)) {
            warn("The release changed during the run: " + releaseAtStart + " -> " + releaseAtEnd);
        }
        SLOAnalysisResult.SignalPilotInfo spInfo = null;
        if (signalPilot != null) {
            String analysisId = null;
            if (signalPilotRunId != null) {
                try {
                    analysisId = signalPilot.end(signalPilotRunId, end);
                    say("SignalPilot: analysis " + analysisId + " queued for run " + signalPilotRunId);
                } catch (IOException e) {
                    signalPilotError = "end failed: " + e.getMessage();
                    error("SignalPilot " + signalPilotError);
                }
            }
            spInfo = new SLOAnalysisResult.SignalPilotInfo(VersionProbe.redact(settings.signalPilotUrl()),
                    signalPilotRunId, analysisId, signalPilotError);
        }

        if (!settings.sloEnabled()) {
            say("SLO evaluation disabled (perfsage.slo.enabled=false); " + aggregator.totalSamples() + " samples seen");
            return;
        }
        List<SloDefinition> slos = declaredSlos != null ? declaredSlos
                : SloReportBuilder.legacyParameterSlos(settings, aggregator.labelNames());
        SLOAnalysisResult result = SloReportBuilder.build(aggregator, slos, sloSource, settings);
        result.setRun(new SLOAnalysisResult.RunInfo(runId, producer, projectName,
                environment != null ? environment.name() : settings.environment(), scenarioName,
                window.startMs() > 0 ? window.startMs() : null, window.startMs() > 0 ? window.steadyStartMs() : null,
                window.endMs() > 0 ? window.endMs() : null, sloSource, releaseAtStart, releaseAtEnd, PERCENTILE_NOTE,
                aggregator.retainedBytes()));
        result.setReveal(revealInfo);
        result.setSignalPilot(spInfo);
        writeReports(result);

        long failed = result.getSloEvaluations().stream().filter(e -> !e.isPassed()).count();
        say("SLO verdict: " + (failed == 0 ? "PASS" : "FAIL") + " (" + (result.getSloEvaluations().size() - failed) + "/"
                + result.getSloEvaluations().size() + " passed)");
        if (failed > 0 && settings.exitOnFailure()) {
            String names = String.join(", ", result.getSloEvaluations().stream()
                    .filter(e -> !e.isPassed()).map(SLOAnalysisResult.SLOEvaluation::getSloId).toList());
            exitHandler.accept(failed + " SLO(s) failed: " + names + " (perfsage.slo.exit.on.failure=true)");
        }
        say("Analysis complete!");
    }

    private void writeReports(SLOAnalysisResult result) {
        Path outputPath = settings.outputDir().resolve(settings.outputFile());
        try {
            Files.createDirectories(outputPath.toAbsolutePath().getParent());
        } catch (IOException e) {
            error("Cannot create report directory " + outputPath.toAbsolutePath().getParent() + ": " + e.getMessage());
            return;
        }
        if (settings.formats().contains("json")) {
            try {
                objectMapper.writeValue(outputPath.toFile(), result);
                say("JSON report written to: " + outputPath.toAbsolutePath());
            } catch (IOException e) {
                error("Failed to write JSON report " + outputPath.toAbsolutePath() + ": " + e.getMessage());
            }
        }
        if (settings.formats().contains("html")) {
            Path html = siblingPath(outputPath, ".html");
            try {
                new HtmlReportGenerator().write(result, html);
                say("HTML report written to: " + html.toAbsolutePath());
            } catch (IOException e) {
                error("Failed to write HTML report " + html.toAbsolutePath() + ": " + e.getMessage());
            }
        }
        if (settings.formats().contains("markdown")) {
            Path md = siblingPath(outputPath, ".md");
            try {
                new MarkdownReportGenerator().write(result, md);
                say("Markdown report written to: " + md.toAbsolutePath());
            } catch (IOException e) {
                error("Failed to write Markdown report " + md.toAbsolutePath() + ": " + e.getMessage());
            }
        }
        if (settings.formats().contains("pdf")) {
            Path pdf = siblingPath(outputPath, ".pdf");
            try {
                new PdfReportGenerator().write(result, pdf);
                say("PDF report written to: " + pdf.toAbsolutePath());
            } catch (IOException e) {
                error("Failed to write PDF report " + pdf.toAbsolutePath() + ": " + e.getMessage());
            }
        }
    }

    /**
     * Makes the JMeter process exit with status 1 once it has finished: a shutdown hook halts with 1
     * after the other hooks had a moment to flush. Only in non-GUI mode; the GUI keeps running.
     */
    private static void exitWithFailureStatus(String summary) {
        if (!JMeter.isNonGUI()) {
            warn("JMeter runs in GUI mode; not changing the exit status (" + summary + ")");
            return;
        }
        warn("JMeter will exit with status 1: " + summary);
        if (EXIT_HOOK_INSTALLED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Thread.sleep(300);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                Runtime.getRuntime().halt(1);
            }, "perfsage-slo-exit-status"));
        }
    }

    private static String replayCommand(Path spoolDir) {
        String jar = "perfsage-slo-reporter-" + listenerVersion() + ".jar";
        CodeSource source = SLOAnalysisListener.class.getProtectionDomain().getCodeSource();
        if (source != null && source.getLocation() != null) {
            try {
                Path self = Paths.get(source.getLocation().toURI());
                if (Files.isRegularFile(self)) {
                    jar = self.toString();
                }
            } catch (URISyntaxException | IllegalArgumentException e) {
                LOG.debug("Cannot turn the listener code source {} into a path: {}", source.getLocation(), e.toString());
            }
        }
        return "REVEAL_TOKEN=... java -jar " + jar + " " + spoolDir;
    }

    static String listenerVersion() {
        String v = SLOAnalysisListener.class.getPackage().getImplementationVersion();
        return v != null ? v : "dev";
    }

    private static Long totalMemoryMb() {
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
            return os.getTotalMemorySize() >> 20;
        }
        return null;
    }

    private static String jmeterHomeOrNull() {
        try {
            return JMeterUtils.getJMeterHome();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String stem(Path p) {
        String fn = p.getFileName().toString();
        int dot = fn.lastIndexOf('.');
        return dot > 0 ? fn.substring(0, dot) : fn;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static Path siblingPath(Path jsonPath, String extensionWithDot) {
        String fn = jsonPath.getFileName().toString();
        int dot = fn.lastIndexOf('.');
        String stem = dot > 0 ? fn.substring(0, dot) : fn;
        return jsonPath.resolveSibling(stem + extensionWithDot);
    }

    private static void say(String msg) {
        System.out.println("[PerfSage] " + msg);
        LOG.info(msg);
    }

    private static void warn(String msg) {
        System.out.println("[PerfSage] WARNING: " + msg);
        LOG.warn(msg);
    }

    private static void error(String msg) {
        System.err.println("[PerfSage] ERROR: " + msg);
        LOG.error(msg);
    }
}
