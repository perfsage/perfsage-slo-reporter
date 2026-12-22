package com.perfsage.jmeter.reveal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
}
