package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Reads the system-under-test version from {@code environments[].version_probe} in
 * {@code perfsage.yaml}: GET {@code url}, then select {@code json_path}.
 * <p>
 * Supported JSON path subset: {@code $}, {@code .name}, {@code ['name']} and {@code [index]}.
 */
public final class VersionProbe {

    private static final ObjectMapper JSON = new ObjectMapper();

    private VersionProbe() {
    }

    public static String fetch(String url, String jsonPath, Duration timeout) throws IOException {
        HttpClient client = HttpClient.newBuilder().connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NORMAL).build();
        HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
                .header("Accept", "application/json").GET().build();
        HttpResponse<byte[]> resp;
        try {
            resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException e) {
            throw new IOException("Version probe " + redact(url) + " failed: " + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Version probe " + redact(url) + " was interrupted", e);
        }
        if (resp.statusCode() / 100 != 2) {
            throw new IOException("Version probe " + redact(url) + " returned HTTP " + resp.statusCode());
        }
        JsonNode doc;
        try {
            doc = JSON.readTree(resp.body());
        } catch (IOException e) {
            throw new IOException("Version probe " + redact(url) + " did not return JSON: " + e.getMessage(), e);
        }
        try {
            return select(doc, jsonPath);
        } catch (IllegalArgumentException e) {
            throw new IOException("Version probe " + redact(url) + ": " + e.getMessage(), e);
        }
    }

    /** The scalar at {@code path} as text. */
    static String select(JsonNode doc, String path) {
        if (path == null || !path.startsWith("$")) {
            throw new IllegalArgumentException("JSON path '" + path + "' must start with $");
        }
        JsonNode cur = doc;
        int i = 1;
        while (i < path.length()) {
            char ch = path.charAt(i);
            String key;
            Integer index = null;
            if (ch == '.') {
                int end = i + 1;
                while (end < path.length() && path.charAt(end) != '.' && path.charAt(end) != '[') {
                    end++;
                }
                key = path.substring(i + 1, end);
                i = end;
            } else if (ch == '[') {
                int close = path.indexOf(']', i);
                if (close < 0) {
                    throw new IllegalArgumentException("JSON path '" + path + "' has an unclosed [");
                }
                String inner = path.substring(i + 1, close).trim();
                if (inner.length() >= 2 && (inner.startsWith("'") && inner.endsWith("'")
                        || inner.startsWith("\"") && inner.endsWith("\""))) {
                    key = inner.substring(1, inner.length() - 1);
                } else {
                    try {
                        index = Integer.parseInt(inner);
                    } catch (NumberFormatException e) {
                        throw new IllegalArgumentException("JSON path '" + path + "' has an unsupported selector [" + inner + "]", e);
                    }
                    key = null;
                }
                i = close + 1;
            } else {
                throw new IllegalArgumentException("JSON path '" + path + "' has an unexpected character '" + ch + "' at " + i);
            }
            String consumed = path.substring(0, i);
            JsonNode next = index != null ? (cur.isArray() ? cur.get(index) : null) : (cur.isObject() ? cur.get(key) : null);
            if (next == null || next.isMissingNode()) {
                throw new IllegalArgumentException("JSON path " + consumed + " not found in the response ("
                        + (index != null ? "index " + index : "key '" + key + "'") + " missing)");
            }
            cur = next;
        }
        if (cur.isContainerNode() || cur.isNull()) {
            throw new IllegalArgumentException("JSON path " + path + " selects " + cur.getNodeType()
                    + ", expected a string or number");
        }
        return cur.asText();
    }

    /** {@code url} without user info and query string, safe to log. */
    public static String redact(String url) {
        try {
            URI u = URI.create(url);
            StringBuilder sb = new StringBuilder();
            sb.append(u.getScheme()).append("://");
            if (u.getRawUserInfo() != null) {
                sb.append("***@");
            }
            sb.append(u.getHost());
            if (u.getPort() >= 0) {
                sb.append(':').append(u.getPort());
            }
            if (u.getRawPath() != null) {
                sb.append(u.getRawPath());
            }
            return sb.toString();
        } catch (IllegalArgumentException e) {
            return "<unparseable URL>";
        }
    }
}
