package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client for the Reveal live-run protocol (perfsage-spec {@code docs/protocols.md} section 2).
 * Outbound HTTP only; the bearer token is sent in a header and never appears in messages.
 */
public class RevealClient {

    /** Frame acknowledgement. */
    public record FrameAck(long ack, boolean abort, String reason) {
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private final String baseUrl;
    private final String token;
    private final Duration timeout;
    private final HttpClient http;

    public RevealClient(String baseUrl, String token, Duration timeout) {
        this.baseUrl = stripSlash(baseUrl);
        this.token = token == null || token.isBlank() ? null : token.trim();
        this.timeout = timeout;
        ExecutorService pool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "perfsage-http");
            t.setDaemon(true);
            return t;
        });
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(timeout)
                .executor(pool).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    public String baseUrl() {
        return baseUrl;
    }

    /** Creates (or re-attaches to) the live run for this Run Context; returns Reveal's live id. */
    public String createRun(byte[] runContextJson) throws RevealException {
        JsonNode body = post("/api/live/runs", runContextJson, null, "application/json");
        return requireText(body, "id", "/api/live/runs");
    }

    public FrameAck postFrame(String liveId, long seq, String producer, byte[] gzNdjson) throws RevealException {
        String path = "/api/live/runs/" + enc(liveId) + "/frames?seq=" + seq + "&producer=" + enc(producer);
        JsonNode body = post(path, gzNdjson, "gzip", "application/x-ndjson");
        if (!body.path("ack").canConvertToLong()) {
            throw new RevealException("POST " + VersionProbe.redact(baseUrl) + path + " returned no numeric 'ack' field",
                    200, -1, null);
        }
        JsonNode reason = body.get("reason");
        return new FrameAck(body.get("ack").asLong(), body.path("abort").asBoolean(false),
                reason == null || reason.isNull() ? null : reason.asText());
    }

    /** Finalises the live run; returns the report id. Repeatable. */
    public String finish(String liveId) throws RevealException {
        String path = "/api/live/runs/" + enc(liveId) + "/finish";
        return requireText(post(path, new byte[0], null, null), "report_id", path);
    }

    protected JsonNode post(String path, byte[] body, String contentEncoding, String contentType) throws RevealException {
        String shown = "POST " + VersionProbe.redact(baseUrl) + path;
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(timeout)
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        if (contentEncoding != null) {
            b.header("Content-Encoding", contentEncoding);
        }
        if (token != null) {
            b.header("Authorization", "Bearer " + token);
        }
        HttpResponse<byte[]> resp;
        try {
            resp = http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new RevealException(shown + " failed: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()), 0, -1, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RevealException(shown + " was interrupted", 0, -1, e);
        }
        int code = resp.statusCode();
        if (code < 200 || code >= 300) {
            long retryAfter = resp.headers().firstValue("Retry-After").map(RevealClient::retryAfterMs).orElse(-1L);
            throw new RevealException(shown + " returned HTTP " + code + snippet(resp.body()), code, retryAfter, null);
        }
        try {
            byte[] raw = resp.body();
            return raw.length == 0 ? JSON.createObjectNode() : JSON.readTree(raw);
        } catch (IOException e) {
            throw new RevealException(shown + " returned HTTP " + code + " with a body that is not JSON" + snippet(resp.body()),
                    code, -1, e);
        }
    }

    static long retryAfterMs(String header) {
        try {
            return Math.max(0, Long.parseLong(header.trim())) * 1000L;
        } catch (NumberFormatException e) {
            try {
                long at = ZonedDateTime.parse(header.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                return Math.max(0, at - System.currentTimeMillis());
            } catch (DateTimeParseException e2) {
                return -1;
            }
        }
    }

    private static String requireText(JsonNode body, String field, String path) throws RevealException {
        JsonNode v = body.get(field);
        if (v == null || !v.isTextual() || v.asText().isEmpty()) {
            throw new RevealException("POST " + path + " response has no '" + field + "' string: " + truncate(body.toString()),
                    200, -1, null);
        }
        return v.asText();
    }

    private static String snippet(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        return ": " + truncate(new String(body, StandardCharsets.UTF_8).strip());
    }

    private static String truncate(String s) {
        return s.length() <= 200 ? s : s.substring(0, 200) + "...";
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20");
    }

    static String stripSlash(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("A base URL is required, got '" + url + "'");
        }
        String u = url.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            throw new IllegalArgumentException("Base URL must start with http:// or https://, got '" + VersionProbe.redact(u) + "'");
        }
        return u;
    }
}
