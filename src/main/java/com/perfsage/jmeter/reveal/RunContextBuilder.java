package com.perfsage.jmeter.reveal;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a {@code perfsage.run-context/1.0} document (perfsage-spec {@code schemas/run-context/1.0.schema.json}).
 * Absent values are omitted rather than written as null. Secrets never enter the document.
 */
public final class RunContextBuilder {

    public static final String SCHEMA = "perfsage.run-context/1.0";
    private static final DateTimeFormatter RFC3339_MILLIS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter RFC3339_SECONDS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    /** Release fields and the layer they came from ({@code flag}, {@code probe} or {@code ci}). */
    public record Release(String version, String gitSha, String build, String source) {

        /**
         * Later layers override earlier ones: CI variables, then the version probe, then an explicit flag.
         * Returns null when nothing is known.
         */
        public static Release resolve(String flagVersion, String probeVersion, CiEnvironment ci) {
            String sha = ci == null ? null : ci.gitSha();
            String build = ci == null ? null : ci.build();
            if (notBlank(flagVersion)) {
                return new Release(flagVersion, sha, build, "flag");
            }
            if (notBlank(probeVersion)) {
                return new Release(probeVersion, sha, build, "probe");
            }
            if (notBlank(sha) || notBlank(build)) {
                return new Release(null, sha, build, "ci");
            }
            return null;
        }
    }

    private final Map<String, Object> doc = new LinkedHashMap<>();
    private final Map<String, String> fieldSources = new LinkedHashMap<>();

    public RunContextBuilder(String runId, String project) {
        if (!notBlank(runId) || !notBlank(project)) {
            throw new IllegalArgumentException("Run Context needs a run_id and a project, got run_id='" + runId
                    + "', project='" + project + "'");
        }
        doc.put("schema", SCHEMA);
        doc.put("run_id", runId);
        doc.put("project", project);
    }

    public RunContextBuilder scenario(String name, String source) {
        if (notBlank(name)) {
            doc.put("scenario", name);
            source("scenario", source);
        }
        return this;
    }

    public RunContextBuilder environment(String name, String source) {
        if (notBlank(name)) {
            section("environment").put("name", name);
            source("environment.name", source);
        }
        return this;
    }

    public RunContextBuilder release(Release r) {
        if (r == null) {
            return this;
        }
        Map<String, Object> rel = section("release");
        put(rel, "version", r.version());
        put(rel, "git_sha", r.gitSha());
        put(rel, "build", r.build());
        rel.put("source", r.source());
        if (notBlank(r.version())) {
            source("release.version", r.source());
        }
        if (notBlank(r.gitSha())) {
            source("release.git_sha", "ci");
        }
        return this;
    }

    public RunContextBuilder sut(List<String> baseUrls, String k8sContext, String namespace, List<String> workloads) {
        Map<String, Object> sut = new LinkedHashMap<>();
        if (baseUrls != null && !baseUrls.isEmpty()) {
            sut.put("base_urls", List.copyOf(baseUrls));
        }
        Map<String, Object> k8s = new LinkedHashMap<>();
        put(k8s, "context", k8sContext);
        put(k8s, "namespace", namespace);
        if (workloads != null && !workloads.isEmpty()) {
            k8s.put("workloads", List.copyOf(workloads));
        }
        if (!k8s.isEmpty()) {
            sut.put("k8s", k8s);
        }
        if (!sut.isEmpty()) {
            doc.put("sut", sut);
        }
        return this;
    }

    public RunContextBuilder generator(String toolVersion, String planHash, String hostId, int cpus, Long memMb, String os) {
        Map<String, Object> gen = section("generator");
        gen.put("tool", "jmeter");
        put(gen, "tool_version", toolVersion);
        put(gen, "plan_hash", planHash);
        if (notBlank(hostId)) {
            Map<String, Object> host = new LinkedHashMap<>();
            host.put("id", hostId);
            if (cpus >= 1) {
                host.put("cpus", cpus);
            }
            if (memMb != null && memMb >= 1) {
                host.put("mem_mb", memMb);
            }
            put(host, "os", os);
            gen.put("hosts", List.of(host));
        }
        return this;
    }

    /**
     * Declared load profile: starts from {@code declared} ({@code perfsage.yaml} scenario) and overlays what
     * the plan itself declares. Thread groups are kept under {@code load_profile.thread_groups}.
     */
    public RunContextBuilder loadProfile(Map<String, Object> declared, PlanInfo plan) {
        Map<String, Object> lp = new LinkedHashMap<>();
        if (declared != null) {
            lp.putAll(declared);
        }
        if (plan != null) {
            if (!"unknown".equals(plan.declaredModel()) || !lp.containsKey("declared_model")) {
                lp.put("declared_model", plan.declaredModel());
            }
            put(lp, "executor", plan.executor());
            putNumber(lp, "target_users", plan.targetUsers());
            putNumber(lp, "target_rps", plan.targetRps());
            putNumber(lp, "ramp_up_s", plan.rampUpS());
            putNumber(lp, "steady_s", plan.steadyS());
            List<Map<String, Object>> groups = new ArrayList<>();
            for (PlanInfo.ThreadGroupInfo g : plan.threadGroups()) {
                Map<String, Object> m = new LinkedHashMap<>();
                put(m, "name", g.name());
                m.put("type", g.type());
                m.put("kind", g.kind());
                putNumber(m, "threads", g.threads());
                putNumber(m, "target_rps", g.targetRps());
                putNumber(m, "ramp_up_s", g.rampUpS());
                putNumber(m, "duration_s", g.durationS());
                putNumber(m, "delay_s", g.delayS());
                put(m, "loops", g.loops());
                if (g.scheduler() != null) {
                    m.put("scheduler", g.scheduler());
                }
                groups.add(m);
            }
            if (!groups.isEmpty()) {
                lp.put("thread_groups", groups);
            }
        }
        lp.values().removeIf(v -> v == null);
        if (!lp.isEmpty()) {
            doc.put("load_profile", lp);
        }
        return this;
    }

    public RunContextBuilder ci(CiEnvironment ci) {
        if (ci == null) {
            return this;
        }
        Map<String, Object> m = section("ci");
        put(m, "provider", ci.provider());
        put(m, "pipeline_id", ci.pipelineId());
        put(m, "url", ci.url());
        put(m, "branch", ci.branch());
        put(m, "pr", ci.pr());
        return this;
    }

    public RunContextBuilder windowStart(Instant start) {
        Map<String, Object> w = new LinkedHashMap<>();
        w.put("start", rfc3339(start));
        doc.put("window", w);
        source("window.start", "derived");
        return this;
    }

    public RunContextBuilder sloRef(String ref) {
        put(doc, "slo_ref", ref);
        return this;
    }

    public RunContextBuilder tags(Map<String, String> tags) {
        if (tags != null && !tags.isEmpty()) {
            doc.put("tags", new LinkedHashMap<>(tags));
        }
        return this;
    }

    public Map<String, Object> build() {
        Map<String, Object> out = new LinkedHashMap<>(doc);
        out.values().removeIf(v -> v instanceof Map<?, ?> m && m.isEmpty());
        if (!fieldSources.isEmpty()) {
            out.put("field_sources", new LinkedHashMap<>(fieldSources));
        }
        return out;
    }

    /** RFC 3339 UTC timestamp; milliseconds are written only when non-zero. */
    public static String rfc3339(Instant t) {
        Instant ms = t.truncatedTo(ChronoUnit.MILLIS);
        return ms.getNano() == 0 ? RFC3339_SECONDS.format(ms) : RFC3339_MILLIS.format(ms);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> section(String key) {
        return (Map<String, Object>) doc.computeIfAbsent(key, k -> new LinkedHashMap<String, Object>());
    }

    private void source(String field, String source) {
        if (notBlank(source)) {
            fieldSources.put(field, source);
        }
    }

    private static void put(Map<String, Object> m, String key, String value) {
        if (notBlank(value)) {
            m.put(key, value);
        }
    }

    private static void putNumber(Map<String, Object> m, String key, Number value) {
        if (value == null) {
            return;
        }
        if (value instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) {
            m.put(key, d.longValue());
        } else {
            m.put(key, value);
        }
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
