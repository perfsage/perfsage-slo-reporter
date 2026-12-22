package com.perfsage.jmeter.reveal;

import java.io.IOException;
import java.nio.file.Path;

/** Run in a child JVM by {@link FrameSpoolTest}: prints whether another process holds the spool lock. */
public final class SpoolLockProbe {

    private SpoolLockProbe() {
    }

    public static void main(String[] args) throws IOException {
        System.out.println(FrameSpool.inUse(Path.of(args[0])));
    }
}
