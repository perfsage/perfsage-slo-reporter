package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaValidatorsConfig;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunContextBuilderTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    static Set<ValidationMessage> validateRunContext(Map<String, Object> ctx) throws Exception {
        JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        SchemaValidatorsConfig config = SchemaValidatorsConfig.builder().formatAssertionsEnabled(true).build();
        try (InputStream in = RunContextBuilderTest.class.getResourceAsStream("/perfsage-spec/schemas/run-context-1.0.schema.json")) {
            // The spec's $id is a URN-like name ("perfsage.run-context/1.0") that the validator rejects as a base URI.
            ObjectNode node = (ObjectNode) JSON.readTree(in);
            node.remove("$id");
            JsonSchema schema = factory.getSchema(node, config);
            JsonNode doc = JSON.valueToTree(ctx);
            return schema.validate(doc);
        }
    }

    @Test
    void fullContextConformsToTheSpecSchema() throws Exception {
        CiEnvironment ci = CiEnvironment.detect(Map.of("GITHUB_ACTIONS", "true", "GITHUB_RUN_ID", "99",
                "GITHUB_SERVER_URL", "https://github.com", "GITHUB_REPOSITORY", "o/r", "GITHUB_REF_NAME", "main",
                "GITHUB_SHA", "abc123", "GITHUB_RUN_NUMBER", "7"));
        PlanInfo plan = JmxPlanInspector.inspect(java.nio.file.Path.of("samples/demo-api-tests.jmx"), k -> null);
        Map<String, Object> ctx = new RunContextBuilder("01JFQZ8M2N4R6T8V0X2Z4B6D8F", "checkout")
                .scenario("peak", "flag")
                .environment("perf-lab-2", "flag")
                .release(RunContextBuilder.Release.resolve(null, "1.4.3", ci))
                .sut(List.of("https://checkout.example.com"), "perf-lab", "shop", List.of("checkout"))
                .generator("5.6.3", plan.planHash(), "inj-1", 8, 16384L, "linux")
                .loadProfile(Map.of("declared_model", "unknown"), plan)
                .ci(ci)
                .windowStart(Instant.parse("2026-12-22T14:00:00Z"))
                .sloRef("perfsage.yaml#sha256:" + "a".repeat(64))
                .tags(Map.of("suite", "nightly"))
                .build();

        Set<ValidationMessage> problems = validateRunContext(ctx);
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals("perfsage.run-context/1.0", ctx.get("schema"));
        @SuppressWarnings("unchecked")
        Map<String, Object> release = (Map<String, Object>) ctx.get("release");
        assertEquals("1.4.3", release.get("version"));
        assertEquals("probe", release.get("source"));
        assertEquals("abc123", release.get("git_sha"));
        @SuppressWarnings("unchecked")
        Map<String, Object> lp = (Map<String, Object>) ctx.get("load_profile");
        assertEquals("closed", lp.get("declared_model"), "the plan's declared model wins over the yaml placeholder");
        assertEquals(50, lp.get("target_users"));
        assertTrue(lp.containsKey("thread_groups"));
        @SuppressWarnings("unchecked")
        Map<String, Object> sources = (Map<String, Object>) ctx.get("field_sources");
        assertEquals("probe", sources.get("release.version"));
        assertEquals("ci", sources.get("release.git_sha"));
        assertEquals("flag", sources.get("environment.name"));
        assertEquals("2026-12-22T14:00:00Z", ((Map<?, ?>) ctx.get("window")).get("start"));
    }

    @Test
    void minimalContextConformsAndHasNoNulls() throws Exception {
        Map<String, Object> ctx = new RunContextBuilder("r1", "p")
                .windowStart(Instant.ofEpochMilli(1_797_948_000_123L)).build();
        assertTrue(validateRunContext(ctx).isEmpty());
        assertFalse(JSON.writeValueAsString(ctx).contains("null"));
        assertEquals("2026-12-22T14:00:00.123Z", ((Map<?, ?>) ctx.get("window")).get("start"));
    }

    @Test
    void releaseSourcesFollowPrecedence() {
        CiEnvironment ci = CiEnvironment.detect(Map.of("GITLAB_CI", "true", "CI_COMMIT_SHA", "s", "CI_PIPELINE_IID", "3"));
        assertEquals("flag", RunContextBuilder.Release.resolve("9.9", "1.0", ci).source());
        assertEquals("probe", RunContextBuilder.Release.resolve(null, "1.0", ci).source());
        RunContextBuilder.Release fromCi = RunContextBuilder.Release.resolve(null, null, ci);
        assertEquals("ci", fromCi.source());
        assertEquals("s", fromCi.gitSha());
        assertEquals(null, fromCi.version());
        assertEquals(null, RunContextBuilder.Release.resolve(null, null, null));
    }
}
