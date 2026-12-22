package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SignalPilotClientTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void postsStartAndEndPerProtocolSection3() throws Exception {
        List<String> calls = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/loadtest/runs", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            calls.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " "
                    + ex.getRequestHeaders().getFirst("Authorization") + " " + body);
            boolean end = ex.getRequestURI().getPath().endsWith("/end");
            byte[] resp = (end ? "{\"run_id\":\"r1\",\"analysis_id\":\"a1\"}" : "{\"run_id\":\"r1\"}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(end ? 202 : 201, resp.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();
        try {
            SignalPilotClient sp = new SignalPilotClient("http://127.0.0.1:" + server.getAddress().getPort() + "/",
                    "sp-token", Duration.ofSeconds(5));
            Map<String, Object> ctx = new RunContextBuilder("r1", "p")
                    .sut(List.of(), null, "shop", List.of())
                    .windowStart(Instant.parse("2026-12-22T14:00:00Z")).build();
            assertEquals("r1", sp.start(ctx));
            assertEquals("a1", sp.end("r1", Instant.parse("2026-12-22T14:30:00Z")));

            assertTrue(calls.get(0).startsWith("POST /api/loadtest/runs Bearer sp-token {"), calls.get(0));
            JsonNode startBody = JSON.readTree(calls.get(0).substring(calls.get(0).indexOf('{')));
            assertEquals("shop", startBody.at("/sut/k8s/namespace").asText());
            assertTrue(calls.get(1).startsWith("POST /api/loadtest/runs/r1/end Bearer sp-token "), calls.get(1));
            assertEquals("2026-12-22T14:30:00Z",
                    JSON.readTree(calls.get(1).substring(calls.get(1).indexOf('{'))).get("end").asText());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void startRequiresANamespace() {
        SignalPilotClient sp = new SignalPilotClient("http://127.0.0.1:1", null, Duration.ofSeconds(1));
        Map<String, Object> ctx = new RunContextBuilder("r1", "p").windowStart(Instant.now()).build();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> sp.start(ctx));
        assertTrue(e.getMessage().contains("sut.k8s.namespace"), e.getMessage());
    }
}
