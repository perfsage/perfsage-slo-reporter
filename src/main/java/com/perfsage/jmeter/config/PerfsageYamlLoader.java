package com.perfsage.jmeter.config;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.perfsage.jmeter.slo.Comparison;
import com.perfsage.jmeter.slo.PercentileMethod;
import com.perfsage.jmeter.slo.SloDefinition;
import com.perfsage.jmeter.slo.SloMetric;
import com.perfsage.jmeter.slo.SloWindow;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads {@code perfsage.yaml} 0.1 and validates it against the rules of
 * {@code perfsage-spec/schemas/perfsage-yaml/0.1.schema.json}. Unknown keys are ignored. Every
 * violation raises {@link PerfsageConfigException} naming the file, the JSON path and the value.
 */
public final class PerfsageYamlLoader {

    private static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory());
    private static final Set<String> TOOLS = Set.of("jmeter", "k6", "locust", "gatling", "generic", "other");
    private static final Set<String> NOTIFY_KINDS = Set.of("slack", "google_chat", "webhook");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final List<String> METRICS =
            List.of("p50", "p90", "p95", "p99", "error_rate_pct", "throughput_rps", "apdex");

    private PerfsageYamlLoader() {
    }

    public static PerfsageProject load(Path file) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (NoSuchFileException e) {
            throw new PerfsageConfigException("perfsage.yaml not found: " + file.toAbsolutePath(), e);
        } catch (IOException e) {
            throw new PerfsageConfigException("Cannot read perfsage.yaml " + file.toAbsolutePath() + ": " + e.getMessage(), e);
        }
        JsonNode root;
        try {
            root = YAML.readTree(bytes);
        } catch (IOException e) {
            throw new PerfsageConfigException("Cannot parse " + file.toAbsolutePath() + " as YAML: " + e.getMessage(), e);
        }
        return new Reader(file).read(root, sha256(bytes));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available in this JVM", e);
        }
    }

    private static final class Reader {
        private final Path file;

        Reader(Path file) {
            this.file = file;
        }

        private PerfsageConfigException fail(String path, String problem) {
            return new PerfsageConfigException(file.toAbsolutePath() + ": " + path + ": " + problem);
        }

        PerfsageProject read(JsonNode root, String sha) {
            if (root == null || !root.isObject()) {
                throw fail("$", "the document must be a mapping, got " + (root == null ? "nothing" : root.getNodeType()));
            }
            JsonNode version = root.get("version");
            if (version == null) {
                throw fail("$.version", "required property is missing");
            }
            boolean versionOk = (version.isTextual() && version.asText().equals("0.1"))
                    || (version.isNumber() && version.doubleValue() == 0.1);
            if (!versionOk) {
                throw fail("$.version", "unsupported version " + version + "; this listener reads perfsage.yaml 0.1");
            }
            String project = requiredString(root, "project", "$.project");

            List<PerfsageProject.Scenario> scenarios = new ArrayList<>();
            for (JsonNode s : array(root, "scenarios", "$.scenarios")) {
                String p = "$.scenarios[" + scenarios.size() + "]";
                requireObject(s, p);
                String tool = optionalString(s, "tool", p + ".tool");
                if (tool != null && !TOOLS.contains(tool)) {
                    throw fail(p + ".tool", "'" + tool + "' is not one of " + TOOLS);
                }
                JsonNode lp = s.get("load_profile");
                if (lp != null && !lp.isObject()) {
                    throw fail(p + ".load_profile", "must be a mapping, got " + lp.getNodeType());
                }
                Map<String, Object> loadProfile = lp == null ? Map.of()
                        : YAML.convertValue(lp, new TypeReference<Map<String, Object>>() { });
                scenarios.add(new PerfsageProject.Scenario(requiredString(s, "name", p + ".name"),
                        optionalString(s, "description", p + ".description"), tool,
                        optionalString(s, "plan", p + ".plan"), loadProfile));
            }

            List<PerfsageProject.Environment> environments = new ArrayList<>();
            for (JsonNode e : array(root, "environments", "$.environments")) {
                String p = "$.environments[" + environments.size() + "]";
                requireObject(e, p);
                String ctx = null;
                String ns = null;
                List<String> workloads = List.of();
                JsonNode k8s = e.get("k8s");
                if (k8s != null) {
                    requireObject(k8s, p + ".k8s");
                    ctx = optionalString(k8s, "context", p + ".k8s.context");
                    ns = optionalString(k8s, "namespace", p + ".k8s.namespace");
                    List<String> w = new ArrayList<>();
                    int i = 0;
                    for (JsonNode n : array(k8s, "workloads", p + ".k8s.workloads")) {
                        if (!n.isTextual()) {
                            throw fail(p + ".k8s.workloads[" + i + "]", "must be a string, got " + n);
                        }
                        w.add(n.asText());
                        i++;
                    }
                    workloads = List.copyOf(w);
                }
                PerfsageProject.VersionProbeSpec probe = null;
                JsonNode vp = e.get("version_probe");
                if (vp != null) {
                    requireObject(vp, p + ".version_probe");
                    probe = new PerfsageProject.VersionProbeSpec(
                            requiredString(vp, "url", p + ".version_probe.url"),
                            requiredString(vp, "json_path", p + ".version_probe.json_path"));
                }
                environments.add(new PerfsageProject.Environment(requiredString(e, "name", p + ".name"),
                        optionalString(e, "base_url", p + ".base_url"), ctx, ns, workloads, probe));
            }

            List<SloDefinition> slos = new ArrayList<>();
            for (JsonNode s : array(root, "slos", "$.slos")) {
                slos.add(slo(s, "$.slos[" + slos.size() + "]"));
            }

            String revealUrl = null;
            String spNamespace = null;
            String spPrometheus = null;
            JsonNode integrations = root.get("integrations");
            if (integrations != null) {
                requireObject(integrations, "$.integrations");
                JsonNode reveal = integrations.get("reveal");
                if (reveal != null) {
                    requireObject(reveal, "$.integrations.reveal");
                    revealUrl = requiredString(reveal, "url", "$.integrations.reveal.url");
                }
                JsonNode sp = integrations.get("signalpilot");
                if (sp != null) {
                    requireObject(sp, "$.integrations.signalpilot");
                    spNamespace = optionalString(sp, "namespace", "$.integrations.signalpilot.namespace");
                    spPrometheus = optionalString(sp, "prometheus_url", "$.integrations.signalpilot.prometheus_url");
                }
                int i = 0;
                for (JsonNode n : array(integrations, "notify", "$.integrations.notify")) {
                    notify(n, "$.integrations.notify[" + i + "]");
                    i++;
                }
            }
            return new PerfsageProject(file, sha, project, List.copyOf(scenarios), List.copyOf(environments),
                    List.copyOf(slos), revealUrl, spNamespace, spPrometheus);
        }

        private SloDefinition slo(JsonNode s, String p) {
            requireObject(s, p);
            String name = requiredString(s, "name", p + ".name");
            String label = requiredString(s, "label", p + ".label");
            String metricName = requiredString(s, "metric", p + ".metric");
            if (!METRICS.contains(metricName)) {
                throw fail(p + ".metric", "'" + metricName + "' is not one of " + METRICS);
            }
            JsonNode thresholdNode = s.get("threshold");
            if (thresholdNode == null) {
                throw fail(p + ".threshold", "required property is missing");
            }
            if (!thresholdNode.isNumber() || !Double.isFinite(thresholdNode.doubleValue())) {
                throw fail(p + ".threshold", "must be a finite number, got " + thresholdNode);
            }
            double threshold = thresholdNode.doubleValue();
            if (threshold < 0) {
                throw fail(p + ".threshold", "must be >= 0, got " + thresholdNode);
            }
            if (metricName.equals("error_rate_pct") && threshold > 100) {
                throw fail(p + ".threshold", "error_rate_pct must be <= 100, got " + thresholdNode);
            }
            if (metricName.equals("apdex") && threshold > 1) {
                throw fail(p + ".threshold", "apdex must be <= 1, got " + thresholdNode);
            }
            String cmp = requiredString(s, "comparison", p + ".comparison");
            if (!cmp.equals("lte") && !cmp.equals("gte")) {
                throw fail(p + ".comparison", "'" + cmp + "' is not one of [lte, gte]");
            }
            boolean percentile = metricName.startsWith("p");
            String methodName = optionalString(s, "percentile_method", p + ".percentile_method");
            PercentileMethod method = null;
            if (methodName != null) {
                try {
                    method = PercentileMethod.fromYaml(methodName);
                } catch (IllegalArgumentException e) {
                    throw fail(p + ".percentile_method", e.getMessage());
                }
            } else if (percentile) {
                throw fail(p + ".percentile_method", "required property is missing (needed for metric " + metricName + ")");
            }
            String windowName = optionalString(s, "window", p + ".window");
            SloWindow window;
            try {
                window = windowName == null ? SloWindow.STEADY_STATE : SloWindow.fromYaml(windowName);
            } catch (IllegalArgumentException e) {
                throw fail(p + ".window", e.getMessage());
            }
            SloMetric metric = switch (metricName) {
                case "error_rate_pct" -> SloMetric.ERROR_RATE_PCT;
                case "throughput_rps" -> SloMetric.THROUGHPUT_RPS;
                case "apdex" -> SloMetric.APDEX;
                default -> SloMetric.LATENCY_PERCENTILE;
            };
            double pct = percentile ? Double.parseDouble(metricName.substring(1)) : 0;
            return new SloDefinition(name, label, metric, pct, threshold, Comparison.parse(cmp), method, window,
                    false, null, "perfsage.yaml");
        }

        private void notify(JsonNode n, String p) {
            requireObject(n, p);
            if (n.has("url") || n.has("webhook_url")) {
                throw fail(p, "a literal webhook URL is a secret and must not be committed; name an environment variable in url_env");
            }
            String kind = requiredString(n, "kind", p + ".kind");
            if (!NOTIFY_KINDS.contains(kind)) {
                throw fail(p + ".kind", "'" + kind + "' is not one of " + NOTIFY_KINDS);
            }
            String env = requiredString(n, "url_env", p + ".url_env");
            if (!ENV_NAME.matcher(env).matches()) {
                throw fail(p + ".url_env", "must be an environment variable name matching ^[A-Za-z_][A-Za-z0-9_]*$");
            }
        }

        private void requireObject(JsonNode n, String p) {
            if (!n.isObject()) {
                throw fail(p, "must be a mapping, got " + n.getNodeType());
            }
        }

        private Iterable<JsonNode> array(JsonNode parent, String key, String p) {
            JsonNode n = parent.get(key);
            if (n == null || n.isNull()) {
                return List.of();
            }
            if (!n.isArray()) {
                throw fail(p, "must be a list, got " + n.getNodeType());
            }
            return n;
        }

        private String requiredString(JsonNode parent, String key, String p) {
            String v = optionalString(parent, key, p);
            if (v == null) {
                throw fail(p, "required property is missing");
            }
            if (v.isEmpty()) {
                throw fail(p, "must not be empty");
            }
            return v;
        }

        private String optionalString(JsonNode parent, String key, String p) {
            JsonNode n = parent.get(key);
            if (n == null || n.isNull()) {
                return null;
            }
            if (!n.isTextual()) {
                throw fail(p, "must be a string, got " + n);
            }
            return n.asText();
        }
    }
}
