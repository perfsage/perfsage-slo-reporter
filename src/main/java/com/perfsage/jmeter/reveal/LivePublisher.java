package com.perfsage.jmeter.reveal;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.GZIPOutputStream;

/**
 * Streams ingest records to a Reveal live run (perfsage-spec {@code docs/protocols.md} section 2).
 * <ul>
 *   <li>{@link #offer} only appends to an in-memory buffer and never waits for I/O. When the buffer is
 *       full the record is dropped and counted.</li>
 *   <li>A sealing thread turns the buffer into gzip NDJSON frames once per flush interval, numbers them
 *       {@code 0, 1, 2, ...} and writes them to the {@link FrameSpool} before anything is sent.</li>
 *   <li>A sending thread posts spooled frames in order and deletes each only after Reveal acknowledges
 *       it. Network errors, 5xx and 429 ({@code Retry-After}) are retried with backoff, so an outage only
 *       grows the spool; a repeated frame is ignored by Reveal, so delivery is exactly once.</li>
 * </ul>
 * Errors that a retry cannot fix (401, 403, other 4xx) stop sending and keep the spool for
 * {@link SpoolReplay}.
 */
public final class LivePublisher {

    public static final long DEFAULT_MAX_SPOOL_BYTES = 1L << 30;
    private static final long MAX_RETRY_AFTER_MS = 60_000;
    private static final int MAX_RUN_RECREATIONS = 3;

    /**
     * @param flushIntervalMs    how often the buffer is sealed into a frame (the protocol cadence is 1000 ms)
     * @param maxRecordsPerFrame records per frame; larger batches are split into consecutive frames
     * @param maxBufferedBytes   in-memory limit for records not yet sealed (approximate, in UTF-16 chars)
     * @param honorAbort         call the abort handler when Reveal answers {@code abort: true}
     * @param maxSpoolBytes      sealed frames beyond this many bytes on disk are dropped and counted
     */
    public record Options(long flushIntervalMs, int maxRecordsPerFrame, long maxBufferedBytes, boolean honorAbort,
                          long minBackoffMs, long maxBackoffMs, long maxSpoolBytes) {

        public Options {
            if (flushIntervalMs < 1 || maxRecordsPerFrame < 1 || maxBufferedBytes < 1 || minBackoffMs < 1
                    || maxBackoffMs < minBackoffMs || maxSpoolBytes < 1) {
                throw new IllegalArgumentException("Invalid live publisher options: " + this);
            }
        }

        public Options(long flushIntervalMs, int maxRecordsPerFrame, long maxBufferedBytes, boolean honorAbort,
                       long minBackoffMs, long maxBackoffMs) {
            this(flushIntervalMs, maxRecordsPerFrame, maxBufferedBytes, honorAbort, minBackoffMs, maxBackoffMs,
                    DEFAULT_MAX_SPOOL_BYTES);
        }

        /** Production settings: one frame per second, up to 5,000 records each, 64 MiB buffer, 1 GiB spool. */
        public static Options defaults(boolean honorAbort, long maxSpoolBytes) {
            return new Options(1_000, 5_000, 64L << 20, honorAbort, 250, 30_000, maxSpoolBytes);
        }
    }

    public record Stats(long recordsOffered, long recordsDropped, long recordsSpooled, long framesSealed,
                        long framesSent, long bytesSent, int framesPending, long maxFramesPending, long throttled,
                        long retries, boolean abortRequested, String abortReason, String lastError) {
    }

    /**
     * @param drained  every frame was acknowledged and the run was finished
     * @param spoolDir where undelivered frames remain when not drained, otherwise null
     */
    public record Result(boolean drained, String reportId, String liveRunId, String error, Stats stats, Path spoolDir) {
    }

    private record Chunk(StringBuilder text, int records) {
    }

    private final RevealClient client;
    private final FrameSpool spool;
    private final String producer;
    private final Options opts;
    private final Consumer<String> abortHandler;

    private final Object bufLock = new Object();
    private StringBuilder current = new StringBuilder();
    private int currentCount;
    private List<Chunk> sealedChunks = new ArrayList<>();
    private long bufferedChars;

    private final Object sealLock = new Object();
    private long nextSeq;

    private final Object wake = new Object();
    private boolean wakePending;

    private final AtomicLong offered = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong spooledRecords = new AtomicLong();
    private final AtomicLong framesSealed = new AtomicLong();
    private final AtomicLong framesSent = new AtomicLong();
    private final AtomicLong bytesSent = new AtomicLong();
    private final AtomicLong maxPending = new AtomicLong();
    private final AtomicLong throttled = new AtomicLong();
    private final AtomicLong retries = new AtomicLong();
    private final AtomicBoolean abortFired = new AtomicBoolean();
    private volatile boolean abortRequested;
    private volatile String abortReason;
    private volatile String lastError;
    private volatile String fatalError;
    private volatile String liveRunId;
    private volatile String reportId;
    private volatile boolean closed;
    private volatile boolean sealingDone;
    private volatile boolean stopSender;
    private volatile boolean done;

    private ScheduledExecutorService sealer;
    private Thread sender;
    private final Object finishLock = new Object();
    private Result result;

    public LivePublisher(RevealClient client, FrameSpool spool, String producer, Options opts,
                         Consumer<String> abortHandler) {
        if (!spool.producer().equals(producer)) {
            throw new IllegalArgumentException("Producer '" + producer + "' does not match the spool producer '"
                    + spool.producer() + "' in " + spool.dir());
        }
        this.client = client;
        this.spool = spool;
        this.producer = producer;
        this.opts = opts;
        this.abortHandler = abortHandler;
        Long newest = spool.newest();
        this.nextSeq = newest == null ? 0 : newest + 1;
        this.liveRunId = spool.liveRunId();
    }

    public synchronized void start() {
        if (sender != null) {
            throw new IllegalStateException("LivePublisher for " + spool.dir() + " was already started");
        }
        ScheduledThreadPoolExecutor s = new ScheduledThreadPoolExecutor(1, r -> daemon(r, "perfsage-reveal-seal"));
        s.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        sealer = s;
        sealer.scheduleWithFixedDelay(this::sealSafely, opts.flushIntervalMs(), opts.flushIntervalMs(), TimeUnit.MILLISECONDS);
        sender = daemon(this::runSender, "perfsage-reveal-send");
        sender.start();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    /** Queues one record. Never blocks on I/O; drops and counts the record when the buffer is full. */
    public void offer(IngestRecord r) {
        offered.incrementAndGet();
        if (closed) {
            dropped.incrementAndGet();
            return;
        }
        synchronized (bufLock) {
            int before = current.length();
            IngestEncoder.append(current, r);
            int len = current.length() - before;
            if (bufferedChars + len > opts.maxBufferedBytes()) {
                current.setLength(before);
                dropped.incrementAndGet();
                return;
            }
            bufferedChars += len;
            if (++currentCount >= opts.maxRecordsPerFrame()) {
                sealedChunks.add(new Chunk(current, currentCount));
                current = new StringBuilder(current.capacity());
                currentCount = 0;
            }
        }
    }

    public Stats stats() {
        return new Stats(offered.get(), dropped.get(), spooledRecords.get(), framesSealed.get(), framesSent.get(),
                bytesSent.get(), spool.pendingFrames(), maxPending.get(), throttled.get(), retries.get(),
                abortRequested, abortReason, lastError);
    }

    private void sealSafely() {
        try {
            seal();
        } catch (RuntimeException e) {
            lastError = "Sealing a frame failed: " + e;
        }
    }

    private void seal() {
        synchronized (sealLock) {
            List<Chunk> chunks;
            synchronized (bufLock) {
                chunks = sealedChunks;
                sealedChunks = new ArrayList<>();
                if (currentCount > 0) {
                    chunks.add(new Chunk(current, currentCount));
                    current = new StringBuilder();
                    currentCount = 0;
                }
                bufferedChars = 0;
            }
            if (chunks.isEmpty()) {
                return;
            }
            for (Chunk c : chunks) {
                if (spool.pendingBytes() >= opts.maxSpoolBytes()) {
                    dropped.addAndGet(c.records());
                    lastError = "Spool " + spool.dir() + " reached its limit of " + opts.maxSpoolBytes()
                            + " bytes; dropped a frame of " + c.records() + " records";
                    continue;
                }
                try {
                    spool.write(nextSeq, gzip(c.text()));
                    nextSeq++;
                    framesSealed.incrementAndGet();
                    spooledRecords.addAndGet(c.records());
                    maxPending.accumulateAndGet(spool.pendingFrames(), Math::max);
                } catch (IOException e) {
                    dropped.addAndGet(c.records());
                    lastError = "Writing frame " + nextSeq + " to spool " + spool.dir() + " failed: " + e.getMessage();
                }
            }
            signal();
        }
    }

    private static byte[] gzip(StringBuilder text) throws IOException {
        byte[] raw = text.toString().getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream bos = new ByteArrayOutputStream(raw.length / 6 + 64);
        try (GZIPOutputStream gz = new GZIPOutputStream(bos, 8192)) {
            gz.write(raw);
        }
        return bos.toByteArray();
    }

    private void signal() {
        synchronized (wake) {
            wakePending = true;
            wake.notifyAll();
        }
    }

    private void waitForWork(long ms) throws InterruptedException {
        synchronized (wake) {
            if (!wakePending) {
                wake.wait(ms);
            }
            wakePending = false;
        }
    }

    private void runSender() {
        long backoff = opts.minBackoffMs();
        int recreations = 0;
        while (!stopSender) {
            try {
                String live = liveRunId;
                if (live == null) {
                    live = client.createRun(spool.runContext());
                    spool.setLiveRunId(live);
                    liveRunId = live;
                }
                Long seq = spool.oldest();
                if (seq == null) {
                    if (sealingDone) {
                        reportId = client.finish(live);
                        spool.deleteAll();
                        done = true;
                        return;
                    }
                    waitForWork(opts.flushIntervalMs());
                    continue;
                }
                byte[] frame = spool.read(seq);
                RevealClient.FrameAck ack = client.postFrame(live, seq, producer, frame);
                if (ack.ack() != seq) {
                    fatalError = "Reveal acknowledged seq " + ack.ack() + " for frame " + seq + " of producer '"
                            + producer + "' in live run " + live + "; stopped sending";
                    return;
                }
                spool.delete(seq);
                framesSent.incrementAndGet();
                bytesSent.addAndGet(frame.length);
                backoff = opts.minBackoffMs();
                recreations = 0;
                if (ack.abort()) {
                    onAbort(ack.reason());
                }
            } catch (RevealException e) {
                lastError = e.getMessage();
                if (e.status() == 404 && liveRunId != null && recreations < MAX_RUN_RECREATIONS) {
                    recreations++;
                    liveRunId = null;
                } else if (!e.retryable()) {
                    fatalError = e.getMessage();
                    return;
                }
                retries.incrementAndGet();
                long delay;
                if (e.status() == 429) {
                    throttled.incrementAndGet();
                    delay = e.retryAfterMs() >= 0 ? Math.min(e.retryAfterMs(), MAX_RETRY_AFTER_MS) : backoff;
                } else {
                    delay = backoff / 2 + ThreadLocalRandom.current().nextLong(backoff / 2 + 1);
                }
                backoff = Math.min(backoff * 2, opts.maxBackoffMs());
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ie) {
                    return;
                }
            } catch (IOException e) {
                fatalError = "Spool I/O in " + spool.dir() + " failed: " + e.getMessage();
                return;
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void onAbort(String reason) {
        abortRequested = true;
        abortReason = reason == null ? "Reveal requested an abort" : reason;
        if (opts.honorAbort() && abortFired.compareAndSet(false, true)) {
            abortHandler.accept(abortReason);
        }
    }

    /**
     * Seals what is buffered, waits up to {@code timeout} for every frame to be acknowledged and then
     * finishes the live run. Idempotent: later calls return the first result.
     */
    public Result finish(Duration timeout) {
        synchronized (finishLock) {
            if (result != null) {
                return result;
            }
            closed = true;
            if (sealer != null) {
                sealer.shutdown();
                try {
                    sealer.awaitTermination(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            seal();
            try {
                spool.setFinishRequested(true);
            } catch (IOException e) {
                lastError = "Recording finish in " + spool.dir() + " failed: " + e.getMessage();
            }
            sealingDone = true;
            signal();
            long millis = timeout.toMillis();
            if (sender != null && millis > 0) {
                try {
                    sender.join(millis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (done) {
                result = new Result(true, reportId, liveRunId, null, stats(), null);
                return result;
            }
            stopSender = true;
            if (sender != null) {
                sender.interrupt();
                try {
                    sender.join(2_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            String error = fatalError != null ? fatalError
                    : "Reveal did not acknowledge every frame within " + timeout.toSeconds() + " s (" + spool.pendingFrames()
                    + " frames pending" + (lastError == null ? "" : "; last error: " + lastError) + ")";
            result = new Result(done, reportId, liveRunId, done ? null : error, stats(), done ? null : spool.dir());
            return result;
        }
    }
}
