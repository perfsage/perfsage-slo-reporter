package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPInputStream;

/**
 * In-process implementation of the Reveal live-run protocol (perfsage-spec protocols.md section 2)
 * that keeps state across {@link #stop()} / {@link #start()}, like a server with durable storage.
 */
public final class RevealStub {

    private static final ObjectMapper JSON = new ObjectMapper();

    public final Map<String, JsonNode> runContexts = new ConcurrentHashMap<>();
    /** live id -> producer -> seq -> lines. */
    public final Map<String, Map<String, TreeMap<Long, List<String>>>> frames = new ConcurrentHashMap<>();
    public final Map<String, Integer> finishCalls = new ConcurrentHashMap<>();
    public final List<String> authHeaders = Collections.synchronizedList(new ArrayList<>());
    public final AtomicInteger frameRequests = new AtomicInteger();
    public final AtomicInteger duplicateFrames = new AtomicInteger();
    public volatile int throttleEveryNth;
    public volatile String retryAfter = "1";
    public volatile int statusOverride;
    public volatile long abortAfterFrames = -1;
    public volatile long responseDelayMs;

    private final int port;
    private HttpServer server;

    RevealStub(int port) {
        this.port = port;
    }

    public static RevealStub startOnFreePort() throws IOException {
        int p;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            p = probe.getLocalPort();
        }
        RevealStub stub = new RevealStub(p);
        stub.start();
        return stub;
    }

    public String url() {
        return "http://127.0.0.1:" + port;
    }

    /** Binds the fixed port, retrying for a few seconds while the previous socket is released. */
    public synchronized void start() throws IOException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (true) {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
                break;
            } catch (BindException e) {
                if (System.currentTimeMillis() > deadline) {
                    throw e;
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
        }
        server.createContext("/api/live/runs", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        server.start();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    /** All records received, de-duplicated by (producer, seq), in delivery order. */
    public List<String> records(String liveId) {
        List<String> out = new ArrayList<>();
        Map<String, TreeMap<Long, List<String>>> byProducer = frames.getOrDefault(liveId, Map.of());
        for (TreeMap<Long, List<String>> seqs : byProducer.values()) {
            for (List<String> lines : seqs.values()) {
                out.addAll(lines);
            }
        }
        return out;
    }

    public String onlyLiveId() {
        if (runContexts.size() != 1) {
            throw new IllegalStateException("expected exactly one live run, got " + runContexts.keySet());
        }
        return runContexts.keySet().iterator().next();
    }

    private void handle(HttpExchange ex) throws IOException {
        try {
            authHeaders.add(String.valueOf(ex.getRequestHeaders().getFirst("Authorization")));
            if (responseDelayMs > 0) {
                Thread.sleep(responseDelayMs);
            }
            if (statusOverride != 0) {
                respond(ex, statusOverride, "{\"error\":\"forced\"}");
                return;
            }
            URI uri = ex.getRequestURI();
            String path = uri.getPath();
            byte[] body = ex.getRequestBody().readAllBytes();
            if (path.equals("/api/live/runs") && ex.getRequestMethod().equals("POST")) {
                JsonNode ctx = JSON.readTree(body);
                String id = "lr-" + ctx.get("run_id").asText();
                boolean existed = runContexts.putIfAbsent(id, ctx) != null;
                respond(ex, existed ? 200 : 201, "{\"id\":\"" + id + "\"}");
                return;
            }
            String[] parts = path.split("/");
            // ["", "api", "live", "runs", id, action]
            if (parts.length == 6 && parts[5].equals("frames")) {
                String id = parts[4];
                if (!runContexts.containsKey(id)) {
                    respond(ex, 404, "{\"error\":\"unknown run\"}");
                    return;
                }
                Map<String, String> q = query(uri.getRawQuery());
                long seq = Long.parseLong(q.get("seq"));
                String producer = q.getOrDefault("producer", "0");
                int n = frameRequests.incrementAndGet();
                if (throttleEveryNth > 0 && n % throttleEveryNth == 0) {
                    ex.getResponseHeaders().add("Retry-After", retryAfter);
                    respond(ex, 429, "{\"error\":\"slow down\"}");
                    return;
                }
                InputStream in = new ByteArrayInputStream(body);
                if ("gzip".equalsIgnoreCase(ex.getRequestHeaders().getFirst("Content-Encoding"))) {
                    in = new GZIPInputStream(in);
                }
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                List<String> lines = new ArrayList<>();
                for (String line : text.split("\n")) {
                    if (!line.isEmpty()) {
                        JSON.readTree(line);
                        lines.add(line);
                    }
                }
                TreeMap<Long, List<String>> seqs = frames.computeIfAbsent(id, k -> new ConcurrentHashMap<>())
                        .computeIfAbsent(producer, k -> new TreeMap<>());
                synchronized (seqs) {
                    if (seqs.containsKey(seq)) {
                        duplicateFrames.incrementAndGet();
                    } else {
                        seqs.put(seq, lines);
                    }
                }
                long total = frames.get(id).values().stream().mapToLong(TreeMap::size).sum();
                boolean abort = abortAfterFrames >= 0 && total > abortAfterFrames;
                respond(ex, 200, "{\"ack\":" + seq + ",\"abort\":" + abort + ",\"reason\":"
                        + (abort ? "\"p99 breached\"" : "null") + "}");
                return;
            }
            if (parts.length == 6 && parts[5].equals("finish")) {
                String id = parts[4];
                if (!runContexts.containsKey(id)) {
                    respond(ex, 404, "{\"error\":\"unknown run\"}");
                    return;
                }
                finishCalls.merge(id, 1, Integer::sum);
                respond(ex, 200, "{\"report_id\":\"rpt-" + id + "\"}");
                return;
            }
            respond(ex, 404, "{\"error\":\"no route\"}");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            respond(ex, 500, "{}");
        }
    }

    private static Map<String, String> query(String raw) {
        Map<String, String> out = new HashMap<>();
        if (raw == null) {
            return out;
        }
        for (String kv : raw.split("&")) {
            int eq = kv.indexOf('=');
            out.put(URLDecoder.decode(kv.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(kv.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    private static void respond(HttpExchange ex, int code, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }
}
