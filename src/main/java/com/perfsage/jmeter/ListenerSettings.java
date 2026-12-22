package com.perfsage.jmeter;

import com.perfsage.jmeter.slo.LegacySloProperties;

import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Listener configuration resolved from, in order of precedence: JMeter properties ({@code -J},
 * {@code user.properties}), Backend Listener parameters, then environment variables.
 * Tokens are read only from properties and environment variables, because listener parameters are
 * saved in the {@code .jmx}; {@link #toString()} never prints them.
 */
public record ListenerSettings(
        Path outputDir, String outputFile, Set<String> formats, boolean sloEnabled, boolean exitOnFailure,
        double targetRps, int percentileThreshold, double latencyThresholdMs, double successRateTargetPercent,
        double apdexThresholdMs, String perfsageYaml, String project, String environment, String scenario,
        String releaseVersion, String revealUrl, String revealToken, String runId, String producer,
        boolean honorAbort, Path spoolDir, Duration drainTimeout, long maxSpoolBytes, String signalPilotUrl,
        String signalPilotToken, String signalPilotNamespace, String versionProbeUrl, String versionProbeJsonPath,
        LegacySloProperties legacy) {

    public static final String DEFAULT_OUTPUT_FILE = "slo-report.json";
    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([A-Za-z0-9_.]+)}");
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * @param jmeterHome JMeter installation directory, used to expand {@code ${JMETER_HOME}}; may be null
     */
    public static ListenerSettings resolve(Map<String, String> params, Properties props, Map<String, String> env,
                                           String jmeterHome) {
        Lookup l = new Lookup(params, props, env);
        LegacySloProperties legacy = LegacySloProperties.parse(props);

        Path outputDir = Path.of(l.value("outputDir", null, null, System.getProperty("user.dir")));
        if (legacy.reportDir() != null) {
            outputDir = Path.of(expand(legacy.reportDir(), LegacySloProperties.PREFIX + "report.dir", jmeterHome, env));
        }
        Set<String> formats = new LinkedHashSet<>();
        if (!legacy.formats().isEmpty()) {
            formats.addAll(legacy.formats());
        } else {
            formats.add("json");
            if (l.bool("generateHtml", null, true)) {
                formats.add("html");
            }
            if (l.bool("generateMarkdown", null, true)) {
                formats.add("markdown");
            }
            if (l.bool("generatePdf", null, false)) {
                formats.add("pdf");
            }
        }

        String spool = l.value("spoolDir", "reveal.spoolDir", null, null);
        Path spoolDir = spool != null ? Path.of(spool)
                : Path.of(System.getProperty("java.io.tmpdir"), "perfsage-reveal-spool");
        long drainSeconds = l.integer("drainTimeoutSeconds", "reveal.drainTimeoutSeconds", 30);
        long maxSpoolMb = l.integer(null, "reveal.spool.maxMb", 1024);
        if (drainSeconds < 0 || maxSpoolMb < 1) {
            throw new IllegalArgumentException("drainTimeoutSeconds must be >= 0 and reveal.spool.maxMb >= 1, got "
                    + drainSeconds + " and " + maxSpoolMb);
        }
        long maxSpoolBytes;
        try {
            maxSpoolBytes = Math.multiplyExact(maxSpoolMb, 1L << 20);
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("reveal.spool.maxMb is too large: " + maxSpoolMb + " MB does not fit in a byte count", e);
        }
        int percentile = (int) l.integer("percentileThreshold", null, 99);
        if (percentile < 1 || percentile > 100) {
            throw new IllegalArgumentException("Listener parameter percentileThreshold must be 1..100, got " + percentile);
        }

        return new ListenerSettings(
                outputDir,
                l.value("outputFile", null, null, DEFAULT_OUTPUT_FILE),
                Set.copyOf(formats),
                legacy.enabled(),
                legacy.exitOnFailure(),
                l.number("targetRps", null, 100),
                percentile,
                l.number("latencyThresholdMs", null, 500),
                l.number("successRateTargetPercent", null, 99),
                l.number("apdexThresholdMs", "perfsage.apdexThresholdMs", 500),
                l.value("perfsageYaml", "perfsage.yaml", "PERFSAGE_YAML", null),
                l.value(null, "perfsage.project", "PERFSAGE_PROJECT", null),
                l.value("environment", "perfsage.environment", "PERFSAGE_ENVIRONMENT", null),
                l.value("scenario", "perfsage.scenario", "PERFSAGE_SCENARIO", null),
                l.value(null, "perfsage.release.version", "PERFSAGE_RELEASE_VERSION", null),
                l.value("revealUrl", "reveal.url", "REVEAL_URL", null),
                l.value(null, "reveal.token", "REVEAL_TOKEN", null),
                l.value(null, "reveal.runId", "PERFSAGE_RUN_ID", null),
                l.value(null, "reveal.producer", null, defaultProducer(env)),
                l.bool("honorAbort", "reveal.honorAbort", false),
                spoolDir,
                Duration.ofSeconds(drainSeconds),
                maxSpoolBytes,
                l.value("signalPilotUrl", "signalpilot.url", "SIGNALPILOT_URL", null),
                l.value(null, "signalpilot.token", "SIGNALPILOT_TOKEN", null),
                l.value(null, "signalpilot.namespace", null, null),
                l.value(null, "perfsage.versionProbe.url", null, null),
                l.value(null, "perfsage.versionProbe.jsonPath", null, null),
                legacy);
    }

    /**
     * {@code <host>-<pid>-<4 random characters>}: unique per listener instance, so independent injectors,
     * two listeners in one plan and re-runs in one JMeter GUI never share a sequence in one Reveal run.
     */
    static String defaultProducer(Map<String, String> env) {
        String host = env.get("HOSTNAME");
        if (host == null || host.isBlank()) {
            host = env.get("COMPUTERNAME");
        }
        if (host == null || host.isBlank()) {
            String jvm = ManagementFactory.getRuntimeMXBean().getName();
            int at = jvm.indexOf('@');
            host = at >= 0 ? jvm.substring(at + 1) : "injector";
        }
        String alphabet = "abcdefghijklmnopqrstuvwxyz0123456789";
        StringBuilder suffix = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            suffix.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        }
        return host.trim().replaceAll("[^A-Za-z0-9._-]", "_") + "-" + ProcessHandle.current().pid() + "-" + suffix;
    }

    /** Expands {@code ${JMETER_HOME}}, system properties and environment variables; unknown names are an error. */
    static String expand(String raw, String key, String jmeterHome, Map<String, String> env) {
        Matcher m = VARIABLE.matcher(raw);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            String v = name.equals("JMETER_HOME") ? jmeterHome : System.getProperty(name, env.get(name));
            if (v == null) {
                throw new IllegalArgumentException("Cannot expand ${" + name + "} in " + key + "=" + raw
                        + ": not JMETER_HOME, a system property or an environment variable");
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    @Override
    public String toString() {
        return "ListenerSettings[outputDir=" + outputDir + ", outputFile=" + outputFile + ", formats=" + formats
                + ", sloEnabled=" + sloEnabled + ", exitOnFailure=" + exitOnFailure + ", perfsageYaml=" + perfsageYaml
                + ", environment=" + environment + ", scenario=" + scenario + ", revealUrl=" + revealUrl
                + ", revealToken=" + (revealToken == null ? "unset" : "set") + ", runId=" + runId
                + ", producer=" + producer + ", honorAbort=" + honorAbort + ", spoolDir=" + spoolDir
                + ", drainTimeout=" + drainTimeout + ", signalPilotUrl=" + signalPilotUrl
                + ", signalPilotToken=" + (signalPilotToken == null ? "unset" : "set") + "]";
    }

    private record Lookup(Map<String, String> params, Properties props, Map<String, String> env) {

        String value(String param, String property, String envVar, String def) {
            if (property != null && notBlank(props.getProperty(property))) {
                return props.getProperty(property).trim();
            }
            if (param != null && notBlank(params.get(param))) {
                return params.get(param).trim();
            }
            if (envVar != null && notBlank(env.get(envVar))) {
                return env.get(envVar).trim();
            }
            return def;
        }

        private String describe(String param, String property) {
            return param != null && notBlank(params.get(param)) && (property == null || !notBlank(props.getProperty(property)))
                    ? "Listener parameter " + param : "JMeter property " + (property != null ? property : param);
        }

        double number(String param, String property, double def) {
            String v = value(param, property, null, null);
            if (v == null) {
                return def;
            }
            try {
                return Double.parseDouble(v);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(describe(param, property) + " must be a number, got '" + v + "'", e);
            }
        }

        long integer(String param, String property, long def) {
            String v = value(param, property, null, null);
            if (v == null) {
                return def;
            }
            try {
                return Long.parseLong(v);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException(describe(param, property) + " must be a whole number, got '" + v + "'", e);
            }
        }

        boolean bool(String param, String property, boolean def) {
            String v = value(param, property, null, null);
            if (v == null) {
                return def;
            }
            return switch (v.toLowerCase(Locale.ROOT)) {
                case "true" -> true;
                case "false" -> false;
                default -> throw new IllegalArgumentException(describe(param, property)
                        + " must be true or false, got '" + v + "'");
            };
        }

        private static boolean notBlank(String s) {
            return s != null && !s.isBlank();
        }
    }
}
