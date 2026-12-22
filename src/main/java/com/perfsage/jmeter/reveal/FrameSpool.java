package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Write-ahead spool of sealed frames for one producer of one run:
 * {@code <root>/<run_id>/<producer>/frame-<seq>.ndjson.gz} plus {@code manifest.json} holding the
 * Reveal URL, the Run Context, the live run id once known and whether finish was requested.
 * Frames are deleted only after Reveal acknowledges them, so a crash or outage loses nothing.
 * The manifest never contains secrets.
 * <p>
 * An open spool holds an exclusive lock on {@code .lock} until {@link #close()} or {@link #deleteAll()},
 * so a replay or a second process can never send or delete frames that a running test still owns.
 */
public final class FrameSpool {

    static final String MANIFEST = "manifest.json";
    static final String MANIFEST_SCHEMA = "perfsage.reveal-listener.spool/1";
    static final String LOCK = ".lock";
    private static final Set<Path> HELD = ConcurrentHashMap.newKeySet();
    private static final boolean WINDOWS = System.getProperty("os.name", "").startsWith("Windows");
    private static final Pattern FRAME = Pattern.compile("frame-(\\d{12})\\.ndjson\\.gz");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path dir;
    private final ObjectNode manifest;
    private final TreeMap<Long, Long> pending = new TreeMap<>();
    private long pendingBytes;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private final Path heldKey;

    private FrameSpool(Path dir, ObjectNode manifest) throws IOException {
        this.dir = dir;
        this.manifest = manifest;
        Path key = dir.toRealPath();
        // On POSIX a process loses its lock when it closes any handle on the file, so this JVM never opens
        // a second handle on a lock it holds: HELD answers for its own spools.
        if (!HELD.add(key)) {
            throw new IOException("Spool " + dir + " is in use by a running test or replay");
        }
        FileChannel ch = null;
        FileLock l = null;
        try {
            ch = FileChannel.open(dir.resolve(LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            l = ch.tryLock();
        } catch (IOException | OverlappingFileLockException e) {
            HELD.remove(key);
            if (ch != null) {
                ch.close();
            }
            throw new IOException("Cannot lock spool " + dir + ": " + e, e);
        }
        if (l == null) {
            HELD.remove(key);
            ch.close();
            throw new IOException("Spool " + dir + " is in use by a running test or replay");
        }
        this.heldKey = key;
        this.lockChannel = ch;
        this.lock = l;
    }

    /** True when an open spool in this JVM or another process holds the lock on {@code dir}. */
    public static boolean inUse(Path dir) throws IOException {
        Path key;
        try {
            key = dir.toRealPath();
        } catch (NoSuchFileException e) {
            return false;
        }
        // Reserving the key keeps this JVM from locking the spool while the probe's handle is open.
        if (!HELD.add(key)) {
            return true;
        }
        try (FileChannel ch = FileChannel.open(dir.resolve(LOCK), StandardOpenOption.WRITE)) {
            FileLock l = ch.tryLock();
            if (l == null) {
                return true;
            }
            l.release();
            return false;
        } catch (NoSuchFileException e) {
            return false;
        } catch (OverlappingFileLockException e) {
            return true;
        } finally {
            HELD.remove(key);
        }
    }

    /** Releases the lock; the frames and the manifest stay on disk. */
    public synchronized void close() throws IOException {
        if (lockChannel.isOpen()) {
            try {
                lock.release();
            } finally {
                try {
                    lockChannel.close();
                } finally {
                    HELD.remove(heldKey);
                }
            }
        }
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
        try {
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
        } catch (IOException | RuntimeException e) {
            spool.close();
            throw e;
        }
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
        } catch (IOException | RuntimeException e) {
            spool.close();
            throw e;
        }
        return spool;
    }

    /** Spool directories under {@code root} (or {@code root} itself when it is one), sorted by path. */
    public static List<Path> findAll(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        // Other processes delete finished spools under the same root at any time; skip what disappears.
        Files.walkFileTree(root, Set.of(), 3, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (file.getFileName().toString().equals(MANIFEST)) {
                    out.add(file.getParent());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) throws IOException {
                if (e instanceof NoSuchFileException) {
                    return FileVisitResult.CONTINUE;
                }
                throw e;
            }
        });
        out.sort(null);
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

    /** Durably stores frame {@code seq} (write and sync a temporary file, rename it, sync the directory). */
    public synchronized void write(long seq, byte[] gz) throws IOException {
        try {
            writeDurably(String.format("frame-%012d.tmp", seq), framePath(seq), gz);
        } catch (IOException e) {
            // A frame that is not tracked as pending must not stay behind for a later replay to send.
            Files.deleteIfExists(framePath(seq));
            throw e;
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

    /** Reads the manifest of a spool that is not open: true when it records a run that Reveal lost. */
    public static boolean recordsLostRun(Path dir) throws IOException {
        return JSON.readTree(dir.resolve(MANIFEST).toFile()).path("run_lost").asBoolean(false);
    }

    /** True once Reveal lost the live run after acknowledging frames; replay cannot complete it. */
    public synchronized boolean runLost() {
        return manifest.path("run_lost").asBoolean(false);
    }

    public synchronized void markRunLost() throws IOException {
        manifest.put("run_lost", true);
        saveManifest();
    }

    public synchronized boolean finishRequested() {
        return manifest.path("finish_requested").asBoolean(false);
    }

    public synchronized void setFinishRequested(boolean requested) throws IOException {
        manifest.put("finish_requested", requested);
        saveManifest();
    }

    /**
     * Removes the spool directory and, when empty, its run directory. Refuses while frames are
     * pending, because they have not been acknowledged.
     */
    public synchronized void deleteAll() throws IOException {
        if (!pending.isEmpty()) {
            throw new IOException("Refusing to delete spool " + dir + ": " + pending.size()
                    + " pending frame(s) have not been acknowledged by Reveal");
        }
        // The manifest goes first, while the lock is still held, so no replay can pick up a finished spool.
        Path lockFile = dir.resolve(LOCK);
        try {
            Files.deleteIfExists(dir.resolve(MANIFEST));
            try (Stream<Path> s = Files.walk(dir)) {
                for (Path p : s.sorted(Comparator.reverseOrder()).toList()) {
                    if (!p.equals(dir) && !p.equals(lockFile)) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        } finally {
            close();
        }
        Files.deleteIfExists(lockFile);
        Files.deleteIfExists(dir);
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
        writeDurably(MANIFEST + ".tmp", dir.resolve(MANIFEST), JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
    }

    private void writeDurably(String tmpName, Path target, byte[] data) throws IOException {
        Path tmp = dir.resolve(tmpName);
        try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE)) {
            ByteBuffer buf = ByteBuffer.wrap(data);
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
            ch.force(true);
        }
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
        if (!WINDOWS) {
            // Makes the rename itself durable; Windows cannot open a directory as a channel.
            try (FileChannel d = FileChannel.open(dir, StandardOpenOption.READ)) {
                d.force(true);
            }
        }
    }
}
