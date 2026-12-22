package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionProbeTest {

    @Test
    void jsonPathSubset() throws Exception {
        ObjectMapper m = new ObjectMapper();
        var doc = m.readTree("{\"build\":{\"version\":\"1.4.3\",\"n\":7},\"apps\":[{\"v\":\"a\"},{\"v\":\"b\"}],\"we.ird\":\"x\"}");
        assertEquals("1.4.3", VersionProbe.select(doc, "$.build.version"));
        assertEquals("7", VersionProbe.select(doc, "$.build.n"));
        assertEquals("b", VersionProbe.select(doc, "$.apps[1].v"));
        assertEquals("x", VersionProbe.select(doc, "$['we.ird']"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> VersionProbe.select(doc, "$.build"));
        assertTrue(e.getMessage().contains("$.build"), e.getMessage());
        e = assertThrows(IllegalArgumentException.class, () -> VersionProbe.select(doc, "$.missing.x"));
        assertTrue(e.getMessage().contains("missing"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> VersionProbe.select(doc, "build.version"));
    }

    @Test
    void fetchesTheVersionOverHttp() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator/info", ex -> respond(ex, 200, "{\"build\":{\"version\":\"2.0.1\"}}"));
        server.createContext("/broken", ex -> respond(ex, 503, "down"));
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            assertEquals("2.0.1", VersionProbe.fetch(base + "/actuator/info", "$.build.version", Duration.ofSeconds(5)));
            IOException e = assertThrows(IOException.class,
                    () -> VersionProbe.fetch(base + "/broken", "$.v", Duration.ofSeconds(5)));
            assertTrue(e.getMessage().contains("503"), e.getMessage());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void networkFailuresNameTheExceptionAndTheRedactedUrl() throws Exception {
        int port;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0)) {
            port = probe.getLocalPort();
        }
        String url = "http://user:pw@127.0.0.1:" + port + "/version?key=secret";
        IOException e = assertThrows(IOException.class, () -> VersionProbe.fetch(url, "$.v", Duration.ofSeconds(2)));
        assertTrue(e.getMessage().contains("ConnectException"), e.getMessage());
        assertTrue(e.getMessage().contains("127.0.0.1:" + port + "/version"), e.getMessage());
        assertTrue(!e.getMessage().contains("secret") && !e.getMessage().contains("pw@"), e.getMessage());
    }

    @Test
    void redactsCredentialsInUrls() {
        assertEquals("https://***@host/x", VersionProbe.redact("https://user:secret@host/x?token=abc"));
        assertEquals("http://host:8080/v", VersionProbe.redact("http://host:8080/v"));
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }
}
