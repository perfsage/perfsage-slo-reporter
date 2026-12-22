# Architecture: Reveal Listener for JMeter

## Overview

Reveal Listener for JMeter (formerly PerfSage SLO Reporter) is a JMeter Backend Listener. It folds
every sample into a streaming aggregator whose memory is bounded by the number of labels. At test end
it evaluates SLOs and writes **JSON** plus optional **HTML**, **Markdown** and **PDF** reports. When a
Reveal URL is set, it also streams every sample to Reveal with exactly-once delivery. Statistical
"anomaly" notes are computed locally; **hints are bundled text**, not calls to an LLM (see
[Hints and future LLM](#hints-and-future-llm-byok)).

```mermaid
flowchart LR
  subgraph jmeter [JMeter engine]
    TG[Thread groups / samplers]
    BL[Backend Listener worker]
    TG -->|SampleResult batches| BL
  end
  subgraph plugin [Reveal Listener]
    AGG[StreamingAggregator]
    EVAL[SloEvaluator]
    OUT[JSON + HTML + MD + PDF]
    PUB[LivePublisher buffer]
    SEAL[Sealer thread: 1 s gzip frames]
    SPOOL[(FrameSpool on disk)]
    SEND[Sender thread]
    BL --> AGG --> EVAL --> OUT
    BL --> PUB --> SEAL --> SPOOL --> SEND
  end
  SEND -->|POST frames?seq=N&producer=P| REVEAL[Reveal]
  plugin -->|start / end| SP[SignalPilot]
```

### Threads

- **The Backend Listener worker** (JMeter's) calls `handleSampleResults`. It only adds each sample to
  the aggregator and appends one NDJSON line to an in-memory buffer. It never touches the network or
  the disk, so samplers never wait for Reveal. If the buffer exceeds 64 MiB, records are dropped and
  counted.
- **The sealer** (`perfsage-reveal-seal`) gzips the buffer once per second into a frame with the
  next sequence number. It writes the frame atomically to the spool, then advances the sequence.
- **The sender** (`perfsage-reveal-send`) posts the oldest spooled frame. It deletes the frame only
  when Reveal acknowledges that sequence. Retries use jittered exponential backoff (250 ms to 30 s).
  On 429 it waits for `Retry-After` (at least 250 ms, at most 60 s). On 404 it creates the live run
  again (at most 3 times), but only while Reveal has acknowledged no frame of this producer. After an
  acknowledgement, a 404 is reported as an incomplete run. A non-retryable status stops delivery and leaves the spool for replay.
- **At teardown**, the listener waits up to `drainTimeoutSeconds` for the spool to empty, then calls
  `finish`. Otherwise it prints the `java -jar … SpoolReplay` command.

### Distributed tests

The Backend Listener implements JMeter's `Remoteable`. In RMI mode the injectors send their samples to
the controller, and the listener runs there: one producer, with the injector (`host:port`) in each
record's `g`. Independent JMeter processes share a run with `-Jreveal.runId`. Each process is a
separate producer (`<host>-<pid>-<random>`) with its own sequence numbers. The spool directory of a
running producer is locked (`.lock`), so replay and other processes skip it.

## Implementation status

| Capability | Status | Location / notes |
|------------|--------|------------------|
| Backend Listener | Implemented | `RevealListener` (= `SLOAnalysisListener`) |
| Bounded-memory aggregation | Implemented | `stats/` (`StreamingAggregator`, `ExactHistogram`, `DdSketch`, `CellSeries`); see [docs/percentiles.md](docs/percentiles.md) |
| SLOs from `perfsage.yaml`, `perfsage.slo.*`, parameters | Implemented | `config/PerfsageYamlLoader`, `slo/LegacySloProperties`, `SloReportBuilder` |
| Live push, spool, replay | Implemented | `reveal/LivePublisher`, `FrameSpool`, `RevealClient`, `SpoolReplay` |
| Run Context v1 | Implemented | `reveal/RunContextBuilder`, `JmxPlanInspector`, `CiEnvironment`, `VersionProbe` |
| SignalPilot start/end | Implemented | `reveal/SignalPilotClient` |
| Statistical anomaly notes | Phase 1 | `SimpleAnomalyDetector` |
| JSON / HTML / Markdown / PDF reports | Implemented | `SLOAnalysisResult`, `report/` |
| Bundled hints (`aiHint` in JSON) | Implemented | `HintCatalog`: **static strings**, not an LLM |
| `SLOReporter` JSON-file config path | Implemented | Separate class for `slo-config.json`; uses the same streaming aggregator |
| zstd frames | Not implemented | Frames are gzip |
| Optional LLM / BYOK | Not implemented | Future |
| Dedicated Swing config panel | Not implemented | Use the standard Backend Listener parameter grid |

## Repository layout

```
src/main/java/com/perfsage/jmeter/
├── RevealListener.java           # Backend Listener (1.0 name)
├── SLOAnalysisListener.java      # Backend Listener implementation (0.1 name)
├── ListenerSettings.java         # Parameters / properties / env resolution
├── SloReportBuilder.java         # Aggregates + SLOs -> SLOAnalysisResult
├── SLOAnalysisResult.java        # JSON report model (version 1.1.0)
├── SLOConfig.java, SLOReporter.java  # JSON-config reporter path
├── analysis/                     # SimpleAnomalyDetector
├── config/                       # perfsage.yaml loader and model
├── report/                       # HintCatalog, HTML / Markdown / PDF generators
├── reveal/                       # Live push, spool, Run Context, SignalPilot, replay CLI
├── slo/                          # SLO definitions, evaluator, legacy properties
└── stats/                        # Streaming aggregation
```

## Hints and future LLM (BYOK)

- The JSON field **`aiHint`** is named for historical reasons. Its values come only from
  **`HintCatalog`**. The root field **`hintSource`** is `static_catalog`, so consumers know that no
  external AI API was called.
- No API key is needed.

## Maven / JMeter dependencies

JMeter artifacts and SLF4J are `provided`. The shaded JAR bundles Jackson and SnakeYAML (relocated to
`com.perfsage.shaded`) and PDFBox. Its manifest `Main-Class` is the spool replay tool.

## Performance notes

- The aggregator's memory is bounded by the number of labels (at most 500). The cost per label is the
  sparse per-millisecond histogram (at most 512 KB) plus at most 128 time cells.
- Measured: 64,982,186 dummy samples in 60 s in a 64 MB JMeter; maximum heap after GC was 38 MB.
