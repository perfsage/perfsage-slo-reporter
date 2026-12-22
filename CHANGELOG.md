# Changelog

All notable changes to PerfSage SLO Reporter will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [1.0.0] - 2026-12-22

PerfSage SLO Reporter becomes **Reveal Listener for JMeter**. The artifact id, the class names and
the `perfsage.slo.*` properties are unchanged.

### Added
- `com.perfsage.jmeter.RevealListener`, the new name for the Backend Listener.
  `com.perfsage.jmeter.SLOAnalysisListener` still works.
- Streaming aggregation with bounded memory. It keeps a per-millisecond histogram per label, which
  is exact below 65.5 s, and 5-second cells with Reveal-identical 0.5 % sketches, which merge so that
  no label holds more than 128. Labels are capped at 500 and failure messages at 100.
  - 10 million samples grew the retained heap by under 1.7 MB.
  - A 64 MB JMeter processed 65 million samples; 0.1.0 ran out of memory in the same setup.
  - Accuracy and memory figures are in `docs/percentiles.md`.
- SLOs from `perfsage.yaml`, with an explicit percentile method (`nearest-rank`, `linear`, `ddsketch`)
  and window (`steady-state` with Reveal's warmup rule, or `full`). Supported metrics: p50–p99, error
  rate, throughput and Apdex. The environment and scenario are selected automatically when unambiguous.
- The `perfsage.slo.*` properties are now read. 0.1 documented them, but its listener never read them.
  - Rules accept the new keys `label`, `method` and `window`.
  - `perfsage.slo.report.format` and `perfsage.slo.report.dir` (with `${JMETER_HOME}` expansion) control
    the reports.
  - `perfsage.slo.exit.on.failure` makes non-GUI JMeter exit with status 1.
- Live push to Reveal (`-Jreveal.url`, token from `REVEAL_TOKEN` or `reveal.token` in `user.properties`):
  - Frames are gzip NDJSON, sent once per second, with sequence numbers and a producer id that is
    unique for each listener (`<host>-<pid>-<random>`).
  - Every frame is spooled to disk before it is sent: the file and the manifest are synced, renamed
    atomically, and the directory is synced (except on Windows). The spool is locked while in use.
  - Retries use jittered backoff, and 429 honours `Retry-After`.
  - A run that returns 404 is created again only if Reveal has not acknowledged any frame yet.
    Otherwise the loss is reported and recorded in the spool, so a replay does not try to complete that run.
  - If delivery does not finish within `drainTimeoutSeconds`, the frames stay in the spool and the
    log prints a `java -jar` replay command.
  - `-Jreveal.honorAbort=true` stops the test when Reveal answers with `abort`. On an RMI controller it
    only logs the request.
  - Sampler threads never wait for the network.
- A Run Context (`perfsage.run-context/1.0`) is sent with the live run. It records the thread groups,
  the plan hash, the declared load model, the CI provider (GitHub Actions, GitLab, Jenkins, Azure
  Pipelines, CircleCI, Buildkite), the release from a version probe (checked at the start and at the
  end) and the Kubernetes namespace, plus the source of each field.
- SignalPilot load-test start and end calls (`-Jsignalpilot.url`, token from `SIGNALPILOT_TOKEN`).
- In RMI distributed tests, each record's generator is the injector (`host:port`). Independent JMeter
  processes can share one Reveal run with `-Jreveal.runId`.
- Invalid configuration prints an error naming the property and the value, and makes non-GUI JMeter exit
  with status 1. It is detected before the spool is created or any network call is made. JMeter skips the test when a listener's setup fails, and would otherwise exit with 0.
- JSON report fields `run`, `reveal` and `signalPilot`; the report `version` is `1.1.0`.
- Listener parameters `apdexThresholdMs`, `perfsageYaml`, `environment`, `scenario`, `revealUrl`,
  `honorAbort`, `drainTimeoutSeconds`, `spoolDir` and `signalPilotUrl`.

### Changed
- Throughput is samples divided by the run duration (first request start to last request end).
  0.1 divided by `analysisWindowSeconds`, which is now ignored with a warning.
- `percentileThreshold` selects the percentile of the per-label latency SLO, as documented. 0.1
  always used p99.
- `SLOReporter` evaluates `ERROR_RATE`, `SUCCESS_RATE` and `THROUGHPUT` SLOs from `slo-config.json`;
  unknown types are reported as skipped.
- Tokens are read only from JMeter properties and environment variables. They are never logged, nor
  written to reports or the spool.
- The plugin catalog entry is renamed to "Reveal Listener for JMeter (PerfSage SLO Reporter)".
- SLF4J is no longer bundled in the JAR; JMeter provides it. Jackson and SnakeYAML are shaded.
- The plugin descriptor's **`screenshotUrl`** uses **`raw.githubusercontent.com`**, so the screenshot loads without GitHub Pages. **`helpUrl`** points at the GitHub README.
- README documents **`jpgc.repo.address`** for Plugins Manager (there is no "Add repository" menu).
- **`distributionManagement`** for GitHub Packages moved behind Maven profile **`github-packages`**. The deprecated JCenter repository was removed from `pom.xml`.
- **`publish.yml`** runs only when OSSRH secrets are configured.

### Removed
- README claims of Slack/e-mail notifications and trend analysis, which were never implemented.

## [0.1.0] - 2026-04-08

### Added
- GitHub Actions release workflow (tag `v*` → attach versioned fat JAR) and Pages workflow for JMeter Plugins Manager descriptor + screenshot asset
- Public plugin repository descriptor at `repo/perfsage-plugins.json`
- Initial release of PerfSage SLO Reporter for Apache JMeter
- SLOReporter class: Main JMeter listener that collects samples and generates SLO analysis reports
- SLOAnalysisListener class: BackendListener implementation for real-time metrics streaming
- SLOConfig model: JSON-based SLO configuration with support for RESPONSE_TIME, ERROR_RATE, SUCCESS_RATE, and THROUGHPUT metrics
- SLOAnalysisResult model: Comprehensive result model with per-label metrics, percentiles (P90/P95/P99), and AI-powered suggestions
- SLOConfiguration: Config loader for threshold settings
- Support for critical vs non-critical SLOs with custom AI hints
- Percentile-based response time analysis (P90, P95, P99)
- JSON report output with aggregate and per-label metrics
- Sample SLO configuration for e-commerce checkout flow
- JMeter SPI service registration for automatic plugin discovery
- plugin.properties for JMeter plugin registration

### Project Structure
- Maven-based build with Java 17
- Dependencies on JMeter 5.6.3, Jackson 2.17.2, SLF4J, JUnit 5
- JAR packaging with Shade plugin for fat JAR
- MIT License
