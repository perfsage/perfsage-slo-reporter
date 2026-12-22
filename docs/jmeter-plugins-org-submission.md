# Listing on jmeter-plugins.org (official catalog)

This page has the text for a pull request to the catalog. The pull request has **not** been opened.

Third-party plugins are listed in [undera/jmeter-plugins](https://github.com/undera/jmeter-plugins),
usually in [`site/dat/repo/various.json`](https://github.com/undera/jmeter-plugins/blob/master/site/dat/repo/various.json).
That file is one JSON array, and each element describes one plugin in the
[Plugin Repository Descriptor Format](https://jmeter-plugins.org/wiki/PluginRepositoryDescriptorFormat/).

## Before opening the pull request

1. Publish the GitHub Release `v1.0.0` with the asset `perfsage-slo-reporter-1.0.0.jar`.
   `.github/workflows/release.yml` builds and attaches it when the tag is pushed.
2. Check that the asset downloads:
   `curl -fsIL https://github.com/perfsage/perfsage-slo-reporter/releases/download/v1.0.0/perfsage-slo-reporter-1.0.0.jar`.
3. Install it once through Plugins Manager with
   `jpgc.repo.address=https://raw.githubusercontent.com/perfsage/perfsage-slo-reporter/main/repo/perfsage-plugins.json`
   to confirm that the descriptor in this repository works.

## Steps

1. Fork `undera/jmeter-plugins` and create a branch from `master`.
2. Add the object below to the array in `site/dat/repo/various.json`. Keep the file's indentation, and
   add a comma after the previous element.
3. Validate the file: `jq empty site/dat/repo/various.json`.
4. Open the pull request against `master` with the title and description below.

## JSON snippet

This snippet is the same as [`repo/perfsage-plugins.json`](../repo/perfsage-plugins.json). The id stays
`perfsage-slo-reporter`, so existing installs upgrade in place. `markerClass` stays the 0.1 class, which
1.0.0 still ships.

```json
{
  "id": "perfsage-slo-reporter",
  "name": "Reveal Listener for JMeter (PerfSage SLO Reporter)",
  "description": "Backend Listener that checks SLOs (p95/p99, error rate, throughput, Apdex) from perfsage.yaml or properties in bounded memory, writes JSON/HTML/Markdown/PDF reports, and can stream every sample live to PerfSage Reveal with an offline spool.",
  "screenshotUrl": "https://raw.githubusercontent.com/perfsage/perfsage-slo-reporter/main/blog/images/perfsage-slo-report-sample.png",
  "helpUrl": "https://github.com/perfsage/perfsage-slo-reporter/blob/main/README.md",
  "vendor": "perfsage.com",
  "markerClass": "com.perfsage.jmeter.SLOAnalysisListener",
  "componentClasses": [
    "com.perfsage.jmeter.SLOAnalysisListener",
    "com.perfsage.jmeter.RevealListener",
    "com.perfsage.jmeter.SLOReporter"
  ],
  "versions": {
    "0.1.0": {
      "downloadUrl": "https://github.com/perfsage/perfsage-slo-reporter/releases/download/v0.1.0/perfsage-slo-reporter-0.1.0.jar",
      "changes": "Initial public release",
      "libs": {},
      "depends": []
    },
    "1.0.0": {
      "downloadUrl": "https://github.com/perfsage/perfsage-slo-reporter/releases/download/v1.0.0/perfsage-slo-reporter-1.0.0.jar",
      "changes": "Reveal Listener for JMeter: bounded-memory streaming aggregation, SLOs from perfsage.yaml (percentile method and window) and perfsage.slo.* properties, optional live push to Reveal with spool and replay, Run Context and SignalPilot start/end. Existing class names and parameters keep working.",
      "libs": {},
      "depends": []
    }
  }
}
```

`libs` is empty because the JAR has no runtime dependencies outside JMeter. Jackson and SnakeYAML are
shaded under `com.perfsage.shaded`, PDFBox is bundled, and SLF4J comes from JMeter.

## Pull request title

```text
Add Reveal Listener for JMeter (PerfSage SLO Reporter) to various.json
```

## Pull request description

```markdown
Adds the community plugin **perfsage-slo-reporter** ("Reveal Listener for JMeter") to `various.json`.

It is a Backend Listener (`com.perfsage.jmeter.RevealListener`; `com.perfsage.jmeter.SLOAnalysisListener`
is the 0.1 name and still works). It does the following:
- checks SLOs (percentiles with an explicit method and window, error rate, throughput, Apdex) using
  memory that is bounded by the number of labels, not by the number of samples;
- writes JSON, HTML, Markdown and optionally PDF reports, and can make non-GUI JMeter exit with status 1
  when an SLO fails;
- optionally streams every sample to PerfSage Reveal over outbound HTTPS, with a disk spool and replay.

- **Repository:** https://github.com/perfsage/perfsage-slo-reporter
- **Release:** https://github.com/perfsage/perfsage-slo-reporter/releases/tag/v1.0.0
- **License:** MIT
- **Requirements:** JMeter 5.6+, Java 17+
- The descriptor follows the Plugin Repository Descriptor Format. `downloadUrl` points at the GitHub
  Release asset, and `screenshotUrl` uses `raw.githubusercontent.com`.
- It was tested in JMeter 5.6.3 non-GUI mode, both standalone and in distributed (RMI) mode.
```

## Keeping it in sync

[`repo/perfsage-plugins.json`](../repo/perfsage-plugins.json) on `main` is the descriptor for
`jpgc.repo.address` installs. For each release, add the new version to both that file and the
`various.json` entry, with the matching `downloadUrl`.
