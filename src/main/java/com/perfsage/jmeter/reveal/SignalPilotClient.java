package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

/**
 * Tells SignalPilot when a load test starts and ends (perfsage-spec {@code docs/protocols.md} section 3),
 * so it analyses the server side for exactly that window. Outbound HTTP only.
 */
public final class SignalPilotClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RevealClient http;

    public SignalPilotClient(String baseUrl, String token, Duration timeout) {
        this.http = new RevealClient(baseUrl, token, timeout);
    }

    /** Registers the run; returns SignalPilot's run id. The Run Context must name {@code sut.k8s.namespace}. */
    public String start(Map<String, Object> runContext) throws IOException {
        Object sut = runContext.get("sut");
        Object k8s = sut instanceof Map<?, ?> m ? m.get("k8s") : null;
        Object ns = k8s instanceof Map<?, ?> m ? m.get("namespace") : null;
        if (!(ns instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("SignalPilot load-test mode needs sut.k8s.namespace in the Run Context "
                    + "(set environments.<name>.k8s.namespace in perfsage.yaml or -Jsignalpilot.namespace) for run "
                    + runContext.get("run_id"));
        }
        JsonNode body = http.post("/api/loadtest/runs", JSON.writeValueAsBytes(runContext), null, "application/json");
        return text(body, "run_id", "/api/loadtest/runs");
    }

    /** Ends the run at {@code end}; returns the analysis id. */
    public String end(String runId, Instant end) throws IOException {
        String path = "/api/loadtest/runs/" + RevealClient.enc(runId) + "/end";
        byte[] body = JSON.writeValueAsBytes(Map.of("end", RunContextBuilder.rfc3339(end)));
        return text(http.post(path, body, null, "application/json"), "analysis_id", path);
    }

    private static String text(JsonNode body, String field, String path) throws RevealException {
        JsonNode v = body.get(field);
        if (v == null || !v.isTextual() || v.asText().isEmpty()) {
            throw new RevealException("POST " + path + " response has no '" + field + "' string: " + body, 200, -1, null);
        }
        return v.asText();
    }
}
