# Percentiles: methods, windows and accuracy

Reveal Listener for JMeter aggregates samples in a stream. It never keeps the samples, so memory
depends on the number of labels, not on the number of samples or the length of the run.
This page describes what is computed and how accurate it is.

## Percentile methods

A `perfsage.yaml` SLO on `p50`, `p90`, `p95` or `p99` must name its `percentile_method`, because
tools disagree on what "p95" means. `perfsage.slo.*` rules accept the same names in `method`; the
default there is `nearest-rank`.

| Method | Definition | Matches |
|--------|------------|---------|
| `nearest-rank` | The value at 1-based rank `ceil(p/100 × n)` of the sorted samples | The textbook nearest-rank definition; SLO Reporter 0.1 |
| `linear` | Linear interpolation between the two closest ranks (`PERCENTILE_CONT`, rank `p/100 × (n − 1)`) | numpy's default, PostgreSQL `percentile_cont` |
| `ddsketch` | Reveal's log-linear sketch, then `PERCENTILE_CONT` interpolation between bucket values | Reveal reports, bucket for bucket |

The `ddsketch` sketch has relative accuracy α = 0.005: bucket *k* covers (γ^(k−1), γ^k] with
γ = (1 + α) / (1 − α), and zero has its own bucket. The Java implementation is a port of Reveal's
`reveal-engine/src/rollup/sketch.rs`; the unit tests check that the bucket boundaries and the
quantiles are the same as Reveal's.

## Windows

| `window` | Samples included |
|----------|------------------|
| `full` | Every sample, from the first request start to the last request end |
| `steady-state` (default in `perfsage.yaml`) | Samples after warmup, using Reveal's warmup rule |

**Warmup rule (same as Reveal).** The run is cut into 5-second buckets. Steady state starts at the
first bucket whose throughput reaches 80 % of the busiest bucket, but never later than half the run.
If no bucket qualifies, steady state starts after the first 10 % of the run.

Throughput (`throughput_rps`) is samples ÷ window duration. Error rate (`error_rate_pct`) is failed ÷
total × 100. Apdex is (satisfied + tolerating ÷ 2) ÷ total, where satisfied is ≤ T, tolerating is
≤ 4T, and T is `apdexThresholdMs` (default 500 ms).

## How values are kept

Per label (and for the whole run) the aggregator keeps:

1. **A whole-run histogram.** It has one counter per whole millisecond below 65,536 ms. JMeter reports
   elapsed time in whole milliseconds, so every method is **exact** below that limit. Counters are
   allocated in pages of 256 ms, only for latency ranges that occur. Elapsed times of 65,536 ms or
   more go into a 0.5 % sketch. The histogram uses at most 512 KB per label; typical web latencies
   use 10–40 KB.
2. **Time cells with one 0.5 % sketch each.** Cells are aligned to the Unix epoch and are 5 s wide.
   When a label would need more than 128 cells, the cells merge along Reveal's ladder (5 s, 10 s,
   30 s, 1 min, 5 min, 10 min, 30 min, 1 h, 2 h, 6 h, 24 h). So cells stay 5 s wide for runs up to
   about 10.7 minutes, and the cell count never exceeds 128 whatever the length of the run.

A `steady-state` window that excludes warmup cells merges the sketches of the cells whose midpoint
is at or after the start of steady state. The steady-state boundary is therefore resolved to the
current cell width (5 s for runs up to 10.7 minutes). When every sample of a label is in steady
state, the exact histogram is used. Throughput is then computed over the steady-state duration.

Labels beyond 500 are pooled into `(other labels)`. Distinct failure messages beyond 100 are counted
under `(other failure messages)`.

## Accuracy, measured

| What | Accuracy | Evidence |
|------|----------|----------|
| `full` window, `nearest-rank` and `linear`, values below 65,536 ms | Exact (equal to sorting every sample) | `ExactHistogramTest` (200,000 samples), `PercentileAccuracyTest` (1,811,537 samples) |
| `full` window, values of 65,536 ms or more | Within 0.5 % relative; measured worst 0.24 % | `PercentileAccuracyTest` |
| `full` window, `ddsketch` | Identical to Reveal's sketch | `ExactHistogramTest`, `DdSketchTest` |
| `steady-state` window that excludes warmup, any method | Ranks exact, values within 0.5 % relative; measured worst 0.47 % over 1,799,481 samples | `PercentileAccuracyTest` |
| Mean, min, max, counts, error rate | Exact on the `full` window; steady-state windows that exclude warmup report counts and error rate exactly, and no mean, min or max | `StreamingAggregatorTest` |

`PercentileAccuracyTest` measures p50, p90, p95, p99, p99.9, p99.99 and p100. The run is 10 minutes
long, with a 60-second warmup at a fifth of the steady rate. Latencies are log-normal, plus a slow
tail of 70–120 s for 1 in 10,000 samples. Each value is compared with a sort of every sample in the
same window.

## Memory, measured

- `BoundedMemoryTest`: 10 million samples over 20 labels (a simulated 10-hour run). Retained heap
  grew by 1.39–1.66 MB between 1 million and 10 million samples (several runs); the test fails above
  4 MB. 101 cells were in use (limit 128).
- Real JMeter 5.6.3, non-GUI, `-Xmx64m`, dummy sampler with no think time, 60 s:
  - 1.0.0 processed 64,982,186 samples and exited with code 0. Maximum heap after GC was 38 MB; the
    aggregator retained 169,276 bytes.
  - SLO Reporter 0.1.0 with the same setup stopped with `OutOfMemoryError: Java heap space` within
    the first 10 seconds, because it kept every sample.
