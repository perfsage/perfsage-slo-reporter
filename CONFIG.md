# Configuration Reference

Reveal Listener for JMeter reads its SLOs from the first source that is present:

1. `perfsage.yaml` (see [README.md](README.md#slos)),
2. the `perfsage.slo.*` JMeter properties described here,
3. the listener parameters `percentileThreshold`, `latencyThresholdMs`, `successRateTargetPercent` and `targetRps`.

The full table of listener parameters, properties and environment variables is in
[README.md](README.md#configuration-reference).

## `perfsage.slo.*` properties

Put them in `$JMETER_HOME/bin/user.properties`, in a file passed with `-q`, or on the command line with `-J`:

```properties
# Global settings
perfsage.slo.enabled=true
perfsage.slo.report.format=html,json
perfsage.slo.report.dir=${JMETER_HOME}/reports
perfsage.slo.exit.on.failure=false

# SLO: p95 response time of one label
perfsage.slo.checkout.name=Checkout Response Time
perfsage.slo.checkout.label=POST /checkout
perfsage.slo.checkout.unit=ms
perfsage.slo.checkout.operator=lte
perfsage.slo.checkout.threshold=500
perfsage.slo.checkout.percentile=95
perfsage.slo.checkout.method=nearest-rank
perfsage.slo.checkout.window=steady-state

# SLO: error rate of the whole run
perfsage.slo.errorRate.name=API Error Rate
perfsage.slo.errorRate.unit=percent
perfsage.slo.errorRate.operator=lte
perfsage.slo.errorRate.threshold=1.0

# SLO: throughput
perfsage.slo.throughput.name=Throughput
perfsage.slo.throughput.unit=tps
perfsage.slo.throughput.operator=gte
perfsage.slo.throughput.threshold=100
```

### Global properties

| Property | Default | Description |
|----------|---------|-------------|
| `perfsage.slo.enabled` | `true` | Evaluate SLOs and write reports |
| `perfsage.slo.report.format` | listener parameters (`json`, `html`, `markdown`) | Comma-separated: `json`, `html`, `markdown` (or `md`), `pdf` |
| `perfsage.slo.report.dir` | listener parameter `outputDir` | Report directory. `${JMETER_HOME}`, system properties and environment variables are expanded; an unknown name is an error |
| `perfsage.slo.exit.on.failure` | `false` | Non-GUI JMeter exits with status 1 when any SLO fails |

### Rule properties

A rule is `perfsage.slo.<rule>.<key>`:

| Key | Required | Description |
|-----|----------|-------------|
| `name` | no (defaults to the rule id) | Human-readable name |
| `unit` | no (`ms`) | `ms` or `s` (response time), `percent` (error rate), `tps` (throughput), `count` (failed samples) |
| `operator` | no (`lte`) | `lte`, `lt`, `gte`, `gt`, `eq` |
| `threshold` | yes | Number, in `unit` |
| `percentile` | no | For `ms`/`s`: 1–100. Without it, the rule checks the mean response time |
| `label` | no (`*`) | Sampler label, or `*` for the whole run |
| `method` | no (`nearest-rank`) | `nearest-rank`, `linear` or `ddsketch` (see [docs/percentiles.md](docs/percentiles.md)) |
| `window` | no (`full`) | `full` or `steady-state` |

An invalid value stops the test at start-up with a message that names the property and the value. Non-GUI JMeter then exits
with status 1.

## CI/CD

```bash
jmeter -n -t perf-tests.jmx -l results.jtl -q ci.properties -Jperfsage.slo.exit.on.failure=true
```

JMeter's exit status is 1 when an SLO fails, after the results file and the reports have been written.
The JSON report (`slo-report.json`) contains every evaluation for later parsing.
