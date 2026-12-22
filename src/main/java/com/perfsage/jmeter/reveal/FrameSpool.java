package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Write-ahead spool of sealed frames for one producer of one run:
 * {@code <root>/<run_id>/<producer>/frame-<seq>.ndjson.gz} plus {@code manifest.json} holding the
 * Reveal URL, the Run Context, the live run id once known and whether finish was requested.
 * Frames are deleted only after Reveal acknowledges them, so a crash or outage loses nothing.
 * The manifest never contains secrets.
 */
public final class FrameSpool {

    static final String MANIFEST = "manifest.json";
    static final String MANIFEST_SCHEMA = "perfsage.reveal-listener.spool/1";
    private static final Pattern FRAME = Pattern.compile("frame-(\\d{12})\\.ndjson\\.gz");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path dir;
    private final ObjectNode manifest;
    private final TreeMap<Long, Long> pending = new TreeMap<>();
    private long pendingBytes;

    private FrameSpool(Path dir, ObjectNode manifest) {
        this.dir = dir;
        this.manifest = manifest;
    }

    public static FrameSpool create(Path root, String revealUrl, String runId, String producer, byte[] runContextJson)
            throws IOException {
        Path dir = root.resolve(safe(runId)).resolve(safe(producer));
        Files.createDirectories(dir);
        ObjectNode m = JSON.createObjectNode();
        m.put("schema", MANIFEST_SCHEMA);
        m.put("reveal_url", revealUrl);
        m.put("run_id", runId);
        m.put("producer", producer);
        m.putNull("live_run_id");
        m.put("finish_requested", false);
        m.set("run_context", JSON.readTree(runContextJson));
        FrameSpool spool = new FrameSpool(dir, m);
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Matcher fm = FRAME.matcher(p.getFileName().toString());
                if (fm.matches()) {
                    throw new IOException("Spool directory " + dir + " already holds frames from an earlier run with run_id "
                            + runId + "; replay or remove it before reusing the run id");
                }
            }
        }
        spool.saveManifest();
        return spool;
    }

    public static FrameSpool open(Path dir) throws IOException {
        Path mf = dir.resolve(MANIFEST);
        JsonNode node = JSON.readTree(Files.readAllBytes(mf));
        if (!(node instanceof ObjectNode m) || !MANIFEST_SCHEMA.equals(m.path("schema").asText())) {
            throw new IOException("Not a Reveal Listener spool manifest (expected schema " + MANIFEST_SCHEMA + "): " + mf);
        }
        FrameSpool spool = new FrameSpool(dir, m);
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Matcher fm = FRAME.matcher(p.getFileName().toString());
                if (fm.matches()) {
                    long size = Files.size(p);
                    spool.pending.put(Long.parseLong(fm.group(1)), size);
                    spool.pendingBytes += size;
                }
            }
        }
        return spool;
    }

    /** Spool directories under {@code root} (or {@code root} itself when it is one), sorted by path. */
    public static List<Path> findAll(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        try (Stream<Path> s = Files.walk(root, 3)) {
            s.filter(p -> p.getFileName().toString().equals(MANIFEST)).map(Path::getParent).sorted().forEach(out::add);
        }
        return out;
    }

    static String safe(String s) {
        String v = s.replaceAll("[^A-Za-z0-9._-]", "_");
        return v.isEmpty() || v.equals(".") || v.equals("..") ? "_" + v.replace('.', '_') : v;
    }

    public Path dir() {
        return dir;
    }

    private Path framePath(long seq) {
        return dir.resolve(String.format("frame-%012d.ndjson.gz", seq));
    }

    /** Durably stores frame {@code seq} (write to a temporary file, then rename). */
    public synchronized void write(long seq, byte[] gz) throws IOException {
        Path tmp = dir.resolve(String.format("frame-%012d.tmp", seq));
        Files.write(tmp, gz);
        try {
            Files.move(tmp, framePath(seq), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, framePath(seq), StandardCopyOption.REPLACE_EXISTING);
        }
        Long old = pending.put(seq, (long) gz.length);
        pendingBytes += gz.length - (old == null ? 0 : old);
    }

    /** Lowest pending sequence number, or null when nothing is pending. */
    public synchronized Long oldest() {
        return pending.isEmpty() ? null : pending.firstKey();
    }

    /** Highest pending sequence number, or null when nothing is pending. */
    public synchronized Long newest() {
        return pending.isEmpty() ? null : pending.lastKey();
    }

    public synchronized byte[] read(long seq) throws IOException {
        return Files.readAllBytes(framePath(seq));
    }

    public synchronized void delete(long seq) throws IOException {
        Files.deleteIfExists(framePath(seq));
        Long size = pending.remove(seq);
        if (size != null) {
            pendingBytes -= size;
        }
    }

    public synchronized int pendingFrames() {
        return pending.size();
    }

    public synchronized long pendingBytes() {
        return pendingBytes;
    }

    public synchronized String revealUrl() {
        return manifest.path("reveal_url").asText();
    }

    public synchronized String runId() {
        return manifest.path("run_id").asText();
    }

    public synchronized String producer() {
        return manifest.path("producer").asText();
    }

    public synchronized byte[] runContext() {
        try {
            return JSON.writeValueAsBytes(manifest.get("run_context"));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot serialise the Run Context from " + dir.resolve(MANIFEST), e);
        }
    }

    public synchronized String liveRunId() {
        JsonNode n = manifest.get("live_run_id");
        return n == null || n.isNull() ? null : n.asText();
    }

    public synchronized void setLiveRunId(String id) throws IOException {
        manifest.put("live_run_id", id);
        saveManifest();
    }

    public synchronized boolean finishRequested() {
        return manifest.path("finish_requested").asBoolean(false);
    }

    public synchronized void setFinishRequested(boolean requested) throws IOException {
        manifest.put("finish_requested", requested);
        saveManifest();
    }

    /** Removes the spool directory and, when empty, its run directory. */
    public synchronized void deleteAll() throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
        pending.clear();
        pendingBytes = 0;
        Path runDir = dir.getParent();
        try (Stream<Path> s = Files.list(runDir)) {
            if (s.findAny().isEmpty()) {
                Files.deleteIfExists(runDir);
            }
        }
    }

    private void saveManifest() throws IOException {
        Path tmp = dir.resolve(MANIFEST + ".tmp");
        Files.write(tmp, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
        try {
            Files.move(tmp, dir.resolve(MANIFEST), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, dir.resolve(MANIFEST), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
