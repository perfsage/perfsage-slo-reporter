package com.perfsage.jmeter.stats;

/**
 * Run timeline in Unix epoch milliseconds: first request start, end of the detected warmup
 * (start of the steady state) and end of the last response.
 */
public record RunWindow(long startMs, long steadyStartMs, long endMs) {

    public static final RunWindow EMPTY = new RunWindow(0, 0, 0);

    public long durationMs() {
        return Math.max(0, endMs - startMs);
    }
}
