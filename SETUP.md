# Setup Guide

This guide walks you through installing and configuring Reveal Listener for JMeter (formerly PerfSage SLO Reporter).

## Prerequisites

- Java Development Kit (JDK) 17 or higher
- Apache Maven 3.8 or higher (only to build from source)
- Apache JMeter 5.6 or higher

## Installation

### Option 1: Build from Source

```bash
# Clone the repository
git clone https://github.com/perfsage/perfsage-slo-reporter.git
cd perfsage-slo-reporter

# Build with Maven
mvn clean package

# Copy the fat JAR to JMeter's lib/ext (exclude -sources / -javadoc if present)
VERSION=$(mvn -q -DforceStdout help:evaluate -Dexpression=project.version)
cp "target/perfsage-slo-reporter-${VERSION}.jar" "$JMETER_HOME/lib/ext/"

# Restart JMeter
```

### Option 2: Download JAR from Releases

Release assets are named `perfsage-slo-reporter-{version}.jar` (for example `perfsage-slo-reporter-1.0.0.jar` for tag `v1.0.0`). Remove older `perfsage-slo-reporter-*.jar` files from `lib/ext` first.

```bash
VERSION=1.0.0
curl -fsSL -o perfsage-slo-reporter.jar \
  "https://github.com/perfsage/perfsage-slo-reporter/releases/download/v${VERSION}/perfsage-slo-reporter-${VERSION}.jar"
cp perfsage-slo-reporter.jar "$JMETER_HOME/lib/ext/"
```

### Option 3: JMeter Plugins Manager

See [README.md](README.md): set **`jpgc.repo.address`** in `user.properties` (there is no “Add repository” menu item).

## Verification

To verify the installation:

1. Open the JMeter GUI.
2. Right-click the test plan or thread group → **Add** → **Listener** → **Backend Listener**.
3. Set **Backend Listener implementation** to `com.perfsage.jmeter.RevealListener` from the class dropdown. `com.perfsage.jmeter.SLOAnalysisListener` is the same listener under its 0.1 name.
4. Run a short test. The console prints `[PerfSage] Reveal Listener for JMeter 1.0.0 initialized` and an SLO verdict, and `slo-report.json`, `slo-report.html` and `slo-report.md` appear in the output directory.

## Configuration

See [CONFIG.md](CONFIG.md) for detailed configuration options.

## Quick Start

1. Add the Backend Listener with `com.perfsage.jmeter.RevealListener` to your test plan
2. Put a `perfsage.yaml` next to the plan, or set `perfsage.slo.*` properties ([CONFIG.md](CONFIG.md))
3. Run `jmeter -n -t plan.jmx -l results.jtl` (add `-Jreveal.url=...` and `REVEAL_TOKEN` for live results in Reveal)
4. Check the console verdict and the generated reports

See [EXAMPLES.md](EXAMPLES.md) for sample configurations and test plans.
