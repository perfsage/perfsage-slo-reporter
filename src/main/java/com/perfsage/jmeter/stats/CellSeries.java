package com.perfsage.jmeter.stats;

import java.util.ArrayList;
import java.util.List;

/**
 * Time buckets aligned to the Unix epoch that coarsen under a fixed cell budget, so a run of any
 * length uses at most {@code maxCells} cells. Widths follow Reveal's ladder (each divides the next),
 * so a coarser view is an exact union of finer ones and the steady-state boundary is resolved to the
 * current bucket width: 5 s for runs up to {@code maxCells × 5 s}.
 */
final class CellSeries {

    static final long[] LADDER_S = {5, 10, 30, 60, 300, 600, 1_800, 3_600, 7_200, 21_600, 86_400};

    static final class Cell {
        long n;
        long err;
        final DdSketch sketch = new DdSketch();

        void merge(Cell o) {
            n += o.n;
            err += o.err;
            sketch.merge(o.sketch);
        }
    }

    private final int maxCells;
    private int widthIdx;
    private long first;
    private ArrayList<Cell> cells = new ArrayList<>();

    CellSeries(int maxCells) {
        if (maxCells < 2) {
            throw new IllegalArgumentException("maxCells must be at least 2, got " + maxCells);
        }
        this.maxCells = maxCells;
    }

    long widthMs() {
        return LADDER_S[widthIdx] * 1000L;
    }

    int size() {
        return cells.size();
    }

    void add(long tsMs, long elapsedMs, boolean success) {
        Cell c = cellFor(tsMs);
        c.n++;
        if (!success) {
            c.err++;
        }
        c.sketch.add(elapsedMs);
    }

    private Cell cellFor(long tsMs) {
        long idx = Math.floorDiv(tsMs, widthMs());
        if (cells.isEmpty()) {
            first = idx;
            cells.add(new Cell());
            return cells.get(0);
        }
        long last = first + cells.size() - 1;
        long span = Math.max(last, idx) - Math.min(first, idx) + 1;
        if (span > maxCells && widthIdx + 1 < LADDER_S.length) {
            while (span > maxCells && widthIdx + 1 < LADDER_S.length) {
                coarsen();
                idx = Math.floorDiv(tsMs, widthMs());
                last = first + cells.size() - 1;
                span = Math.max(last, idx) - Math.min(first, idx) + 1;
            }
        }
        if (idx < first) {
            int grow = Math.toIntExact(first - idx);
            ArrayList<Cell> next = new ArrayList<>(cells.size() + grow);
            for (int i = 0; i < grow; i++) {
                next.add(null);
            }
            next.addAll(cells);
            cells = next;
            first = idx;
        }
        int pos = Math.toIntExact(idx - first);
        while (pos >= cells.size()) {
            cells.add(null);
        }
        Cell c = cells.get(pos);
        if (c == null) {
            c = new Cell();
            cells.set(pos, c);
        }
        return c;
    }

    private void coarsen() {
        long oldW = widthMs();
        long oldFirst = first;
        ArrayList<Cell> old = cells;
        widthIdx++;
        long w = widthMs();
        cells = new ArrayList<>();
        first = Math.floorDiv(oldFirst * oldW, w);
        for (int i = 0; i < old.size(); i++) {
            Cell c = old.get(i);
            if (c == null) {
                continue;
            }
            long idx = Math.floorDiv((oldFirst + i) * oldW, w);
            int pos = Math.toIntExact(idx - first);
            while (pos >= cells.size()) {
                cells.add(null);
            }
            Cell target = cells.get(pos);
            if (target == null) {
                cells.set(pos, c);
            } else {
                target.merge(c);
            }
        }
    }

    /** Non-empty cells as {@code (start ms, cell)} pairs in time order. */
    List<Object[]> nonEmpty() {
        List<Object[]> out = new ArrayList<>();
        long w = widthMs();
        for (int i = 0; i < cells.size(); i++) {
            Cell c = cells.get(i);
            if (c != null && c.n > 0) {
                out.add(new Object[]{(first + i) * w, c});
            }
        }
        return out;
    }

    /**
     * Counts re-aggregated to {@code wantS}-second buckets (never finer than stored), as Reveal's
     * {@code Series::resample}. Returns the effective width in seconds followed by
     * {@code [bucket start ms, count]} pairs.
     */
    ResampledCounts resample(long wantS) {
        long storedS = LADDER_S[widthIdx];
        long eff = Math.max(wantS, storedS);
        if (eff % storedS != 0) {
            eff = (eff / storedS + 1) * storedS;
        }
        long w = eff * 1000L;
        List<long[]> out = new ArrayList<>();
        for (Object[] e : nonEmpty()) {
            long start = (long) e[0];
            long n = ((Cell) e[1]).n;
            long b = Math.floorDiv(start, w) * w;
            if (!out.isEmpty() && out.get(out.size() - 1)[0] == b) {
                out.get(out.size() - 1)[1] += n;
            } else {
                out.add(new long[]{b, n});
            }
        }
        return new ResampledCounts(eff, out);
    }

    record ResampledCounts(long widthS, List<long[]> buckets) {
    }

    long retainedBytes() {
        long bytes = 48L + 8L * cells.size();
        for (Cell c : cells) {
            if (c != null) {
                bytes += 32L + c.sketch.retainedBytes();
            }
        }
        return bytes;
    }
}
