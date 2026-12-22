package com.perfsage.jmeter.reveal;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LivePublisherTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final List<LivePublisher> publishers = new ArrayList<>();
    private RevealStub stub;

    @AfterEach
    void tearDown() {
        for (LivePublisher p : publishers) {
            p.finish(Duration.ZERO);
        }
        if (stub != null) {
            stub.stop();
        }
    }

    private LivePublisher publisher(Path spoolRoot, String runId, boolean honorAbort, List<String> aborts,
                                    long maxBufferedBytes) throws Exception {
        Map<String, Object> ctx = new RunContextBuilder(runId, "proj").windowStart(Instant.now()).build();
        FrameSpool spool = FrameSpool.create(spoolRoot, stub.url(), runId, "inj-1", JSON.writeValueAsBytes(ctx));
        RevealClient client = new RevealClient(stub.url(), "tok-secret", Duration.ofSeconds(5));
        LivePublisher.Options opts = new LivePublisher.Options(200, 500, maxBufferedBytes, honorAbort, 50, 400);
        LivePublisher p = new LivePublisher(client, spool, "inj-1", opts, aborts::add);
        publishers.add(p);
        p.start();
        return p;
    }

    private static IngestRecord record(int i) {
        return new IngestRecord(1_797_948_000_000L + i, i % 500, "GET /item", i % 97 != 0, "200", "fail",
                100, 50, 10, "id-" + i, "inj-1", 3, 1);
    }

    private static void assertExactlyOnce(RevealStub stub, int expected) throws Exception {
        String liveId = stub.onlyLiveId();
        List<String> lines = stub.records(liveId);
        Set<String> ids = new HashSet<>();
        for (String line : lines) {
            assertTrue(ids.add(JSON.readTree(line).get("tid").asText()), "duplicate record " + line);
        }
        assertEquals(expected, ids.size());
        for (int i = 0; i < expected; i++) {
            assertTrue(ids.contains("id-" + i), "missing id-" + i);
        }
        TreeMap<Long, List<String>> seqs = stub.frames.get(liveId).get("inj-1");
        assertEquals(0L, seqs.firstKey());
        assertEquals(seqs.size() - 1, seqs.lastKey().longValue(), "sequence numbers are contiguous from 0");
    }

    @Test
    void deliversEveryRecordExactlyOnceAndFinishes(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        LivePublisher p = publisher(dir, "run-a", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 5_000; i++) {
            p.offer(record(i));
            if (i % 1_000 == 0) {
                Thread.sleep(150);
            }
        }
        LivePublisher.Result r = p.finish(Duration.ofSeconds(20));
        assertTrue(r.drained(), r.toString());
        assertEquals("rpt-lr-run-a", r.reportId());
        assertExactlyOnce(stub, 5_000);
        assertEquals(1, stub.finishCalls.get("lr-run-a"));
        assertTrue(stub.authHeaders.stream().allMatch(h -> h.equals("Bearer tok-secret")));
        try (Stream<Path> s = Files.list(dir)) {
            assertEquals(0, s.count(), "spool is removed after a clean finish");
        }
        assertEquals(5_000, r.stats().recordsOffered());
        assertEquals(0, r.stats().recordsDropped());
    }

    @Test
    void spoolsDuringAnOutageAndReplaysExactlyOnce(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        LivePublisher p = publisher(dir, "run-b", false, new ArrayList<>(), 64L << 20);
        int i = 0;
        for (; i < 1_000; i++) {
            p.offer(record(i));
        }
        Thread.sleep(600);
        stub.stop();
        long until = System.currentTimeMillis() + 2_500;
        while (System.currentTimeMillis() < until) {
            for (int k = 0; k < 200; k++, i++) {
                p.offer(record(i));
            }
            Thread.sleep(100);
        }
        assertTrue(p.stats().framesPending() > 0, "frames are spooled while Reveal is down");
        stub.start();
        for (int k = 0; k < 500; k++, i++) {
            p.offer(record(i));
        }
        LivePublisher.Result r = p.finish(Duration.ofSeconds(30));
        assertTrue(r.drained(), r.toString());
        assertExactlyOnce(stub, i);
    }

    @Test
    void honoursRetryAfterOn429(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.throttleEveryNth = 3;
        LivePublisher p = publisher(dir, "run-c", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 3_000; i++) {
            p.offer(record(i));
            if (i % 500 == 0) {
                Thread.sleep(250);
            }
        }
        LivePublisher.Result r = p.finish(Duration.ofSeconds(30));
        assertTrue(r.drained(), r.toString());
        assertExactlyOnce(stub, 3_000);
        assertTrue(r.stats().throttled() > 0);
    }

    @Test
    void abortIsHonouredOnlyWhenEnabled(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.abortAfterFrames = 0;
        List<String> aborts = new CopyOnWriteArrayList<>();
        LivePublisher on = publisher(dir.resolve("on"), "run-d", true, aborts, 64L << 20);
        on.offer(record(0));
        on.finish(Duration.ofSeconds(10));
        assertEquals(List.of("p99 breached"), aborts);

        List<String> ignored = new CopyOnWriteArrayList<>();
        LivePublisher off = publisher(dir.resolve("off"), "run-e", false, ignored, 64L << 20);
        off.offer(record(0));
        LivePublisher.Result r = off.finish(Duration.ofSeconds(10));
        assertTrue(ignored.isEmpty());
        assertTrue(r.stats().abortRequested());
    }

    @Test
    void authenticationFailureStopsPushingAndKeepsTheSpoolForReplay(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.statusOverride = 401;
        LivePublisher p = publisher(dir, "run-f", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 300; i++) {
            p.offer(record(i));
        }
        long t0 = System.nanoTime();
        LivePublisher.Result r = p.finish(Duration.ofSeconds(20));
        assertTrue(Duration.ofNanos(System.nanoTime() - t0).toSeconds() < 10, "a fatal error does not wait for the drain timeout");
        assertFalse(r.drained());
        assertTrue(r.error().contains("401"), r.error());
        assertFalse(r.error().contains("tok-secret"), "the token is never part of an error message");

        stub.statusOverride = 0;
        List<SpoolReplay.Outcome> outcomes = SpoolReplay.replay(dir, "tok-secret", Duration.ofSeconds(20));
        assertEquals(1, outcomes.size());
        assertTrue(outcomes.get(0).finished(), outcomes.get(0).toString());
        assertExactlyOnce(stub, 300);
        assertEquals(1, stub.finishCalls.get("lr-run-f"));
    }

    @Test
    void offerNeverBlocksWhenRevealHangsAndOverflowIsCounted(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.responseDelayMs = 3_000;
        LivePublisher p = publisher(dir, "run-g", false, new ArrayList<>(), 256 * 1024);
        long t0 = System.nanoTime();
        for (int i = 0; i < 200_000; i++) {
            p.offer(record(i));
        }
        long ms = Duration.ofNanos(System.nanoTime() - t0).toMillis();
        assertTrue(ms < 3_000, "offering 200k records took " + ms + " ms");
        assertTrue(p.stats().recordsDropped() > 0, "a full in-memory buffer drops and counts records");
    }

    @Test
    void revealDownAtStartCreatesTheRunLater(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.stop();
        LivePublisher p = publisher(dir, "run-h", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 800; i++) {
            p.offer(record(i));
        }
        Thread.sleep(1_000);
        stub.start();
        LivePublisher.Result r = p.finish(Duration.ofSeconds(20));
        assertTrue(r.drained(), r.toString());
        assertExactlyOnce(stub, 800);
        assertTrue(new String(JSON.writeValueAsBytes(stub.runContexts.get("lr-run-h")), StandardCharsets.UTF_8)
                .contains("\"run_id\":\"run-h\""));
    }

    @Test
    void finishNeverDropsTheLastFrameWhenTheSenderRacesTeardown(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        LivePublisher p = publisher(dir, "run-race", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 100; i++) {
            p.offer(record(i));
        }
        long until = System.currentTimeMillis() + 10_000;
        while ((stub.runContexts.isEmpty() || stub.records(stub.onlyLiveId()).size() < 100)
                && System.currentTimeMillis() < until) {
            Thread.sleep(20);
        }
        Path manifest = dir.resolve("run-race").resolve("inj-1").resolve(FrameSpool.MANIFEST);
        java.util.concurrent.CountDownLatch sawEmpty = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean(true);
        // The sender has just seen an empty spool; teardown then seals the last frame before the sender acts.
        p.senderSpoolChecked = seq -> {
            if (seq == null && armed.compareAndSet(true, false)) {
                sawEmpty.countDown();
                long deadline = System.currentTimeMillis() + 5_000;
                while (!finishRequested(manifest) && System.currentTimeMillis() < deadline) {
                    sleepQuietly(5);
                }
                sleepQuietly(100);
            }
        };
        assertTrue(sawEmpty.await(5, java.util.concurrent.TimeUnit.SECONDS));
        for (int i = 100; i < 150; i++) {
            p.offer(record(i));
        }
        LivePublisher.Result r = p.finish(Duration.ofSeconds(20));
        assertTrue(r.drained(), r.toString());
        assertExactlyOnce(stub, 150);
    }

    @Test
    void revealLosingTheRunAfterAcknowledgingFramesIsReportedNotHidden(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        LivePublisher p = publisher(dir, "run-lost", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 500; i++) {
            p.offer(record(i));
        }
        long until = System.currentTimeMillis() + 10_000;
        while ((stub.runContexts.isEmpty() || stub.records(stub.onlyLiveId()).size() < 500)
                && System.currentTimeMillis() < until) {
            Thread.sleep(20);
        }
        stub.runContexts.clear();
        stub.frames.clear();
        for (int i = 500; i < 700; i++) {
            p.offer(record(i));
        }
        LivePublisher.Result r = p.finish(Duration.ofSeconds(10));
        assertFalse(r.drained(), r.toString());
        assertTrue(r.error().contains("404") && r.error().contains("acknowledged"), r.error());
        assertFalse(r.replayable(), "replaying into a run Reveal has lost cannot complete it");
        assertTrue(r.spoolDir() != null && Files.isDirectory(r.spoolDir()), "undelivered frames stay in the spool");
        assertTrue(stub.runContexts.isEmpty(), "no second live run that silently lacks the acknowledged frames");

        int framesBefore = stub.frameRequests.get();
        FrameSpool again = FrameSpool.open(r.spoolDir());
        LivePublisher replay = new LivePublisher(new RevealClient(stub.url(), "tok-secret", Duration.ofSeconds(5)), again,
                "inj-1", new LivePublisher.Options(200, 500, 64L << 20, false, 50, 400), reason -> { });
        publishers.add(replay);
        replay.start();
        LivePublisher.Result r2 = replay.finish(Duration.ofSeconds(5));
        assertFalse(r2.drained(), r2.toString());
        assertFalse(r2.replayable(), "the lost run is remembered in the spool");
        assertEquals(framesBefore, stub.frameRequests.get(), "a replay does not send frames into a run Reveal lost");
        assertTrue(stub.runContexts.isEmpty());
    }

    @Test
    void aCleanupFailureAfterFinishIsReportedAsAWarning(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        LivePublisher p = publisher(dir, "run-clean", false, new ArrayList<>(), 64L << 20);
        for (int i = 0; i < 10; i++) {
            p.offer(record(i));
        }
        Path spoolDir = FrameSpool.findAll(dir).get(0);
        Path stuck = Files.createDirectory(spoolDir.resolve("stuck"));
        Files.write(stuck.resolve("f"), new byte[]{1});
        Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            LivePublisher.Result r = p.finish(Duration.ofSeconds(10));
            assertTrue(r.drained(), r.toString());
            assertEquals(1, stub.finishCalls.get("lr-run-clean"));
            assertTrue(r.warning() != null && r.warning().contains("removing spool"), String.valueOf(r.warning()));
            assertFalse(FrameSpool.inUse(spoolDir), "the lock is released");
        } finally {
            Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        assertExactlyOnce(stub, 10);
    }

    @Test
    void retryAfterZeroStillBacksOff(@TempDir Path dir) throws Exception {
        stub = RevealStub.startOnFreePort();
        stub.throttleEveryNth = 1;
        stub.retryAfter = "0";
        LivePublisher p = publisher(dir, "run-ra0", false, new ArrayList<>(), 64L << 20);
        p.offer(record(0));
        Thread.sleep(1_000);
        int requests = stub.frameRequests.get();
        assertTrue(requests > 0 && requests < 40, requests + " frame requests in about 0.8 s with Retry-After: 0");
    }

    private static boolean finishRequested(Path manifest) {
        try {
            return JSON.readTree(manifest.toFile()).path("finish_requested").asBoolean(false);
        } catch (java.io.IOException e) {
            return false;
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
