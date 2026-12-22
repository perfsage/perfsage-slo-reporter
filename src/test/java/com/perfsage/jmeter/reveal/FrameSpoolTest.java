package com.perfsage.jmeter.reveal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameSpoolTest {

    @Test
    void framesComeBackInSequenceOrderAndSurviveReopen(@TempDir Path root) throws Exception {
        FrameSpool spool = FrameSpool.create(root, "http://reveal:8080", "run-1", "host a/1", "{\"run_id\":\"run-1\"}".getBytes(StandardCharsets.UTF_8));
        spool.write(2, new byte[]{2});
        spool.write(0, new byte[]{0});
        spool.write(1, new byte[]{1, 1});
        assertEquals(3, spool.pendingFrames());
        assertEquals(4, spool.pendingBytes());
        assertEquals(0L, spool.oldest());
        assertArrayEquals(new byte[]{0}, spool.read(0));
        spool.delete(0);
        assertEquals(1L, spool.oldest());
        spool.setLiveRunId("lr-1");
        spool.setFinishRequested(true);
        spool.close();

        FrameSpool reopened = FrameSpool.open(spool.dir());
        assertEquals(2, reopened.pendingFrames());
        assertEquals(1L, reopened.oldest());
        assertEquals("lr-1", reopened.liveRunId());
        assertTrue(reopened.finishRequested());
        assertEquals("http://reveal:8080", reopened.revealUrl());
        assertEquals("host a/1", reopened.producer());
        assertEquals("run-1", reopened.runId());
        assertTrue(new String(reopened.runContext(), StandardCharsets.UTF_8).contains("run-1"));
        assertTrue(spool.dir().getFileName().toString().matches("[A-Za-z0-9._-]+"), spool.dir().toString());

        reopened.delete(1);
        reopened.delete(2);
        assertNull(reopened.oldest());
        reopened.deleteAll();
        assertFalse(Files.exists(spool.dir()));
        assertEquals(List.of(), FrameSpool.findAll(root));
    }

    @Test
    void findAllDiscoversLeftoverSpools(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        FrameSpool b = FrameSpool.create(root, "http://r", "run-2", "p2", new byte[]{'{', '}'});
        a.write(0, new byte[]{1});
        assertEquals(2, FrameSpool.findAll(root).size());
        assertTrue(FrameSpool.findAll(root).contains(b.dir()));
        assertEquals(List.of(a.dir()), FrameSpool.findAll(a.dir()));
    }

    @Test
    void aSpoolInUseCannotBeOpenedAgainUntilClosed(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        assertTrue(FrameSpool.inUse(a.dir()));
        IOException e = assertThrows(IOException.class, () -> FrameSpool.open(a.dir()));
        assertTrue(e.getMessage().contains("in use"), e.getMessage());
        List<SpoolReplay.Outcome> outcomes = SpoolReplay.replay(root, null, Duration.ofSeconds(1));
        assertEquals(1, outcomes.size());
        assertFalse(outcomes.get(0).finished());
        assertTrue(outcomes.get(0).error().contains("in use"), outcomes.get(0).error());
        a.close();
        assertFalse(FrameSpool.inUse(a.dir()));
        FrameSpool.open(a.dir()).close();
    }

    @Test
    void deleteAllRefusesWhileFramesArePending(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        a.write(0, new byte[]{1});
        IOException e = assertThrows(IOException.class, a::deleteAll);
        assertTrue(e.getMessage().contains("1 pending"), e.getMessage());
        assertTrue(Files.exists(a.dir()));
    }

    @Test
    void probingASpoolHeldByThisJvmKeepsTheLockForOtherProcesses(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        assertTrue(FrameSpool.inUse(a.dir()), "in-JVM probe");
        assertThrows(IOException.class, () -> FrameSpool.open(a.dir()));
        assertEquals("true", probeFromAnotherProcess(a.dir()), "the lock must survive in-JVM probes");
        a.close();
        assertEquals("false", probeFromAnotherProcess(a.dir()));
    }

    private static String probeFromAnotherProcess(Path dir) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process p = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                SpoolLockProbe.class.getName(), dir.toString()).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
        assertEquals(0, p.waitFor(), out);
        return out;
    }

    @Test
    void aFailedCreateReleasesTheLock(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        a.write(0, new byte[]{1});
        a.close();
        IOException e = assertThrows(IOException.class, () -> FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'}));
        assertTrue(e.getMessage().contains("already holds frames"), e.getMessage());
        assertFalse(FrameSpool.inUse(a.dir()), "the refused create must not keep the lock");
        FrameSpool.open(a.dir()).close();
    }

    @Test
    void aFailedDeleteAllReleasesTheLock(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        Path stuck = Files.createDirectory(a.dir().resolve("stuck"));
        Files.write(stuck.resolve("f"), new byte[]{1});
        Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assertThrows(IOException.class, a::deleteAll);
            assertFalse(FrameSpool.inUse(a.dir()), "a failed cleanup must not keep the lock");
        } finally {
            Files.setPosixFilePermissions(stuck, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void aLostRunIsRememberedAcrossReopen(@TempDir Path root) throws Exception {
        FrameSpool a = FrameSpool.create(root, "http://r", "run-1", "p1", new byte[]{'{', '}'});
        assertFalse(a.runLost());
        a.markRunLost();
        a.close();
        FrameSpool b = FrameSpool.open(a.dir());
        assertTrue(b.runLost());
        b.close();
    }

}
