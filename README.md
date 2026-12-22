# Reveal Listener for JMeter

[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg?style=flat-square)](https://opensource.org/licenses/MIT)
[![CI Build](https://img.shields.io/github/actions/workflow/status/perfsage/perfsage-slo-reporter/ci.yml?branch=main&style=flat-square&logo=github)](https://github.com/perfsage/perfsage-slo-reporter/actions)
[![Java](https://img.shields.io/badge/Java-17+-orange.svg?style=flat-square&logo=openjdk)](https://openjdk.org/)
[![PerfSage](https://img.shields.io/badge/PerfSage-Website-purple?style=for-the-badge)](https://perfsage.com)

> **SLO verdicts for every JMeter run, and live results in [Reveal](https://github.com/perfsage/reveal).**
> Formerly *PerfSage SLO Reporter*: same artifact, same class names, same `perfsage.slo.*` properties.

Reveal Listener is a JMeter Backend Listener. It does two things:

- **Offline (default).** It checks every sample against your SLOs, using memory that stays bounded
  however long the run is. At the end it writes JSON, HTML and Markdown reports (and PDF if enabled),
  prints a verdict, and can fail the JMeter process in CI.
- **Live, when you set a Reveal URL.** It streams every sample to Reveal once per second. If Reveal
  cannot be reached, it spools to disk and replays later, so each sample arrives exactly once. It
  sends a Run Context (thread groups, plan hash, CI, release), and can tell SignalPilot when the
  test starts and ends.

All connections are outbound. Nothing listens on a port.

## Install

**Plugins Manager.** Add this repository's catalog to `$JMETER_HOME/bin/user.properties`, restart
JMeter, then install **Reveal Listener for JMeter** from *Options → Plugins Manager → Available Plugins*:

```properties
jpgc.repo.address=https://jmeter-plugins.org/repo/;https://raw.githubusercontent.com/perfsage/perfsage-slo-reporter/main/repo/perfsage-plugins.json
```

**Release JAR.**

```bash
VERSION=1.0.0
curl -fsSL -o "$JMETER_HOME/lib/ext/perfsage-slo-reporter-${VERSION}.jar" \
  "https://github.com/perfsage/perfsage-slo-reporter/releases/download/v${VERSION}/perfsage-slo-reporter-${VERSION}.jar"
```

Remove any older `perfsage-slo-reporter-*.jar` from `lib/ext` first.

**From source:** `mvn -B clean verify`, then copy `target/perfsage-slo-reporter-1.0.0.jar` to `$JMETER_HOME/lib/ext/`.

Requirements: Java 17+ and JMeter 5.6+.

## Add it to a test plan

Add **Listener → Backend Listener**. Set the implementation to `com.perfsage.jmeter.RevealListener`.
`com.perfsage.jmeter.SLOAnalysisListener` is the same class under its 0.1 name; existing plans keep working.

The listener always sends request start times, as Reveal expects. To compare a `.jtl` with Reveal, set
`sampleresult.timestamp.start=true` so that the `.jtl` uses start times too.

## SLOs

The listener uses the first of these sources that is present:

1. **`perfsage.yaml`.** The listener uses the file named by the `perfsageYaml` parameter, the
   `-Jperfsage.yaml=` property or `PERFSAGE_YAML`. Otherwise it uses `perfsage.yaml` next to the `.jmx`,
   if there is one. The file follows the PerfSage `perfsage.yaml` 0.1 schema. Each SLO names
   its percentile method and window:

   ```yaml
   version: "0.1"
   project: shop
   scenarios:
     - name: checkout-200u
       tool: jmeter
       plan: checkout.jmx
       load_profile: { declared_model: closed }
   environments:
     - name: staging
       base_url: https://staging.shop.example
       k8s: { namespace: shop }
       version_probe: { url: https://staging.shop.example/version, json_path: $.build.version }
   slos:
     - { name: checkout-p95, label: "POST /checkout", metric: p95, threshold: 800, comparison: lte,
         percentile_method: nearest-rank, window: steady-state }
     - { name: errors, label: "*", metric: error_rate_pct, threshold: 1, comparison: lte }
     - { name: rps, label: "*", metric: throughput_rps, threshold: 50, comparison: gte }
   integrations:
     reveal: { url: https://reveal.internal:8080 }
   ```

   Metrics: `p50`, `p90`, `p95`, `p99`, `error_rate_pct`, `throughput_rps`, `apdex`. Windows: `steady-state`
   (default; uses Reveal's warmup rule) and `full`. The environment is picked with `-Jperfsage.environment=`,
   or is the only one defined. The scenario is picked with `-Jperfsage.scenario=`, or is the one whose
   `plan` matches the `.jmx` file name.
2. **`perfsage.slo.*` properties** (the 0.1 format; see [samples/slo.properties](samples/slo.properties)).
   Each rule may now also set `label`, `method` (`nearest-rank` by default) and `window` (`full` by default).
3. **Listener parameters** `percentileThreshold`, `latencyThresholdMs`, `successRateTargetPercent` and `targetRps`.
   These give a latency SLO for each label, plus throughput and availability SLOs, as in 0.1.

Percentiles of the whole run are exact below 65.5 s. Steady-state percentiles are within 0.5 %.
Measured accuracy and memory figures are in [docs/percentiles.md](docs/percentiles.md).

`-Jperfsage.slo.exit.on.failure=true` makes non-GUI JMeter exit with status 1 when any SLO fails.
The results file is complete before the exit.
Invalid configuration also makes non-GUI JMeter exit with status 1. The message names the property
and the value. JMeter skips the test in that case.

## Live push to Reveal

```bash
export REVEAL_TOKEN=...            # never put tokens in the .jmx or on the command line
jmeter -n -t checkout.jmx -l results.jtl -Jreveal.url=https://reveal.internal:8080
```

- The listener batches samples into gzip NDJSON frames once per second. Each frame has a sequence
  number and the producer id (`<host>-<pid>-<4 random characters>`, unique per listener). The listener
  calls Reveal from its own threads;
  sampler threads never wait for the network.
- A frame is written to the spool before it is sent, and deleted only after Reveal acknowledges it.
  On a network error, 5xx or 408, the listener retries with jittered backoff, and on 429 it waits for
  `Retry-After`. Reveal ignores repeated sequence numbers, so a retry never counts a sample twice.
- If Reveal answers 404 for the live run before acknowledging any frame, the listener creates the run
  again. After frames were acknowledged, re-sending them is impossible, because acknowledged frames are
  deleted. In that case the listener stops, reports that the run in Reveal is incomplete, and keeps the
  remaining frames in the spool. Replay cannot complete such a run: the spool records the loss, the
  log prints no replay command for it, and a replay sends nothing and exits with status 1.
- When the test ends, the listener waits up to `drainTimeoutSeconds` (default 30) for the spool to
  empty, then asks Reveal to finish the run. If Reveal is still unreachable, the frames stay in the
  spool and the log prints the command that sends them later:

  ```bash
  REVEAL_TOKEN=... java -jar perfsage-slo-reporter-1.0.0.jar /tmp/perfsage-reveal-spool/<run>/<producer>
  ```

  The spool remembers the Reveal URL and the live run. Replay reads the token only from `REVEAL_TOKEN`.
  It exits with status 0 once Reveal has acknowledged every frame and finished the run, or with status
  1 and keeps the spool otherwise. A running test locks its spool, so neither replay nor another test
  can touch it. At start, the listener warns about spools that earlier runs left behind.
- `-Jreveal.honorAbort=true` stops the test when Reveal answers a frame with `abort` (for example, an
  SLO breach in Reveal). It is off by default. On an RMI controller, JMeter offers no API to stop
  the remote injectors. There the listener only logs the request; stop the test with `bin/stoptest.sh`.
- The Run Context (`perfsage.run-context/1.0`) records the thread groups (type, threads, ramp-up and
  duration; target concurrency for the Concurrency Thread Group and target rate for the Arrivals Thread
  Groups), the declared load model (closed, or open), the SHA-256 of the `.jmx`, the
  CI provider, commit and build URL (GitHub Actions, GitLab, Jenkins, CircleCI, Azure Pipelines,
  Buildkite), the release from the version probe or `-Jperfsage.release.version`, and the
  Kubernetes namespace. It also records the source of each field.

### Distributed tests

- **JMeter remote (RMI) mode** (`-R host1,host2`). JMeter runs Backend Listeners on the controller,
  which receives every injector's samples. Set the `reveal.*` properties with `-J` on the controller,
  not with `-G`. Each record's generator (`g`) is the injector (`host:port`).
- **Independent JMeter processes** (Kubernetes jobs, a CI matrix). Give every process the same
  `-Jreveal.runId=<id>`. Each pushes as its own producer with its own sequence numbers into one
  Reveal run. Point SignalPilot at only one of them.

## SignalPilot

With `-Jsignalpilot.url=https://signalpilot.internal` (token from `SIGNALPILOT_TOKEN`), the listener
calls `POST /api/loadtest/runs` when the test starts and `/end` when it ends. It needs a Kubernetes
namespace from `perfsage.yaml` (`environments[].k8s.namespace`) or from `-Jsignalpilot.namespace=`. If
SignalPilot fails, the listener logs the error and the test continues. The analysis id goes into the report.

## Configuration reference

JMeter properties (`-J`, `user.properties`) override listener parameters, which override environment
variables. Tokens come only from properties or environment variables. The listener never logs them, and
never writes them to reports or the spool. Pass tokens through the environment variables, or through
`user.properties` or a `-q` file. Don't use `-J`: JMeter itself logs every `-J` value to `jmeter.log`.

| Listener parameter | Property | Environment | Default | Meaning |
|--------------------|----------|-------------|---------|---------|
| `perfsageYaml` | `perfsage.yaml` | `PERFSAGE_YAML` | `perfsage.yaml` next to the plan | SLO and project file |
| `environment` | `perfsage.environment` | `PERFSAGE_ENVIRONMENT` | the only one | `perfsage.yaml` environment |
| `scenario` | `perfsage.scenario` | `PERFSAGE_SCENARIO` | matched by plan | `perfsage.yaml` scenario |
| — | `perfsage.project` | `PERFSAGE_PROJECT` | from `perfsage.yaml` | Project name |
| — | `perfsage.release.version` | `PERFSAGE_RELEASE_VERSION` | version probe | Release under test |
| — | `perfsage.versionProbe.url`, `perfsage.versionProbe.jsonPath` | — | from `perfsage.yaml` | Release probe override |
| `revealUrl` | `reveal.url` | `REVEAL_URL` | none: offline | Reveal base URL |
| — | `reveal.token` | `REVEAL_TOKEN` | none | Reveal bearer token |
| — | `reveal.runId` | `PERFSAGE_RUN_ID` | a new ULID | Shared run id for several processes |
| — | `reveal.producer` | — | `<host>-<pid>-<random>` | Producer id |
| `honorAbort` | `reveal.honorAbort` | — | `false` | Stop the test when Reveal says abort |
| `drainTimeoutSeconds` | `reveal.drainTimeoutSeconds` | — | `30` | Wait for delivery at the end of the test |
| `spoolDir` | `reveal.spoolDir` | — | `$TMPDIR/perfsage-reveal-spool` | Spool root |
| — | `reveal.spool.maxMb` | — | `1024` | Spool limit; beyond it frames are dropped and counted |
| `signalPilotUrl` | `signalpilot.url` | `SIGNALPILOT_URL` | none | SignalPilot base URL |
| — | `signalpilot.token` | `SIGNALPILOT_TOKEN` | none | SignalPilot bearer token |
| — | `signalpilot.namespace` | — | from `perfsage.yaml` | Kubernetes namespace |
| `apdexThresholdMs` | `perfsage.apdexThresholdMs` | — | `500` | Apdex T |
| `outputDir`, `outputFile` | `perfsage.slo.report.dir` | — | working dir, `slo-report.json` | Report location (`${JMETER_HOME}`, system properties and env vars are expanded) |
| `generateHtml`, `generateMarkdown`, `generatePdf` | `perfsage.slo.report.format` | — | `true`, `true`, `false` | Report formats (`json,html,markdown,pdf`) |
| — | `perfsage.slo.enabled` | — | `true` | Evaluate SLOs |
| — | `perfsage.slo.exit.on.failure` | — | `false` | Exit status 1 when an SLO fails (non-GUI) |
| `percentileThreshold`, `latencyThresholdMs`, `successRateTargetPercent`, `targetRps` | — | — | `99`, `500`, `99`, `100` | Parameter SLOs (used when there is no other source) |

`analysisWindowSeconds` is still accepted, but is ignored with a warning. Throughput is now samples
divided by the run duration.

The JSON report keeps the 0.1 fields (its `version` is now `1.1.0`). It adds `run` (ids, timeline,
SLO source, releases), `reveal` (delivery counts, report id, spool directory if delivery did not
finish) and `signalPilot`.

## Documentation

| Document | Description |
|----------|-------------|
| [docs/percentiles.md](docs/percentiles.md) | Percentile methods, windows, measured accuracy and memory |
| [CONFIG.md](CONFIG.md) | `perfsage.slo.*` property format |
| [SETUP.md](SETUP.md) | Installation and verification |
| [EXAMPLES.md](EXAMPLES.md) | Examples |
| [docs/jmeter-plugins-org-submission.md](docs/jmeter-plugins-org-submission.md) | Text for the jmeter-plugins.org catalog pull request |
| [CHANGELOG.md](CHANGELOG.md) | Version history |

## License

MIT, free forever. See [LICENSE](LICENSE).

---

**PerfSage**: [perfsage.com](https://perfsage.com) | hello@perfsage.com
