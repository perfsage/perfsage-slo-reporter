# Examples

This document contains practical examples of Reveal Listener for JMeter (formerly PerfSage SLO Reporter) configurations for common use cases.

## Table of Contents

- [E-commerce Checkout](#e-commerce-checkout)
- [API Microservices](#api-microservices)
- [Database Query Performance](#database-query-performance)
- [Frontend Page Load](#frontend-page-load)
- [CI/CD Pipeline Integration](#cicd-pipeline-integration)
- [Sample JMeter Test Plan Structure](#sample-jmeter-test-plan-structure)

---

## E-commerce Checkout

A realistic example for an e-commerce platform's checkout flow.

```properties
# Global settings
perfsage.slo.enabled=true
perfsage.slo.report.format=html,json
perfsage.slo.report.dir=${JMETER_HOME}/reports/ecommerce
perfsage.slo.exit.on.failure=true

# Checkout page response time (95th percentile < 2s)
perfsage.slo.checkout.name=Checkout Page Response Time
perfsage.slo.checkout.unit=ms
perfsage.slo.checkout.operator=lte
perfsage.slo.checkout.threshold=2000
perfsage.slo.checkout.percentile=95

# Product search response time (95th percentile < 500ms)
perfsage.slo.search.name=Product Search Response Time
perfsage.slo.search.unit=ms
perfsage.slo.search.operator=lte
perfsage.slo.search.threshold=500
perfsage.slo.search.percentile=95

# Cart operations error rate (< 0.5%)
perfsage.slo.carterr.name=Cart Operations Error Rate
perfsage.slo.carterr.unit=percent
perfsage.slo.carterr.operator=lte
perfsage.slo.carterr.threshold=0.5

# Payment gateway throughput (> 50 TPS)
perfsage.slo.payment.name=Payment Gateway Throughput
perfsage.slo.payment.unit=tps
perfsage.slo.payment.operator=gte
perfsage.slo.payment.threshold=50
```

---

## API Microservices

Example for a microservices-based API platform.

```properties
# Global settings
perfsage.slo.enabled=true
perfsage.slo.report.format=json
perfsage.slo.report.dir=${user.dir}/api-reports
perfsage.slo.exit.on.failure=true

# Auth service response time (< 100ms)
perfsage.slo.auth.name=Auth Service Response Time
perfsage.slo.auth.unit=ms
perfsage.slo.auth.operator=lte
perfsage.slo.auth.threshold=100
perfsage.slo.auth.percentile=99

# User API error rate (< 0.1%)
perfsage.slo.userapi.name=User API Error Rate
perfsage.slo.userapi.unit=percent
perfsage.slo.userapi.operator=lte
perfsage.slo.userapi.threshold=0.1

# Order service throughput (> 200 TPS)
perfsage.slo.order.name=Order Service Throughput
perfsage.slo.order.unit=tps
perfsage.slo.order.operator=gte
perfsage.slo.order.threshold=200

# Database connection errors (< 0)
perfsage.slo.dberr.name=Database Connection Errors
perfsage.slo.dberr.unit=count
perfsage.slo.dberr.operator=lte
perfsage.slo.dberr.threshold=0
```

---

## Database Query Performance

Monitoring database query performance in a data-intensive application.

```properties
perfsage.slo.enabled=true
perfsage.slo.report.format=html,json
perfsage.slo.report.dir=${JMETER_HOME}/reports/db

# SELECT query response time (< 50ms at p95)
perfsage.slo.select.name=SELECT Query Response Time
perfsage.slo.select.unit=ms
perfsage.slo.select.operator=lte
perfsage.slo.select.threshold=50
perfsage.slo.select.percentile=95

# INSERT/UPDATE response time (< 100ms at p90)
perfsage.slo.write.name=Write Query Response Time
perfsage.slo.write.unit=ms
perfsage.slo.write.operator=lte
perfsage.slo.write.threshold=100
perfsage.slo.write.percentile=90

# Query failure rate (< 0.01%)
perfsage.slo.queryfail.name=Query Failure Rate
perfsage.slo.queryfail.unit=percent
perfsage.slo.queryfail.operator=lte
perfsage.slo.queryfail.threshold=0.01
```

---

## Frontend Page Load

Example for frontend performance monitoring using synthetic tests.

```properties
perfsage.slo.enabled=true
perfsage.slo.report.format=html
perfsage.slo.report.dir=${JMETER_HOME}/reports/frontend

# Homepage load time (< 2s)
perfsage.slo.homepage.name=Homepage Load Time
perfsage.slo.homepage.unit=ms
perfsage.slo.homepage.operator=lte
perfsage.slo.homepage.threshold=2000
perfsage.slo.homepage.percentile=90

# First Contentful Paint simulation (< 1.5s)
perfsage.slo.fcp.name=First Contentful Paint
perfsage.slo.fcp.unit=ms
perfsage.slo.fcp.operator=lte
perfsage.slo.fcp.threshold=1500
perfsage.slo.fcp.percentile=75

# Resource load error rate (< 1%)
perfsage.slo.resources.name=Resource Load Error Rate
perfsage.slo.resources.unit=percent
perfsage.slo.resources.operator=lte
perfsage.slo.resources.threshold=1
```

---

## CI/CD Pipeline Integration

Example configuration optimized for CI/CD environments.

```properties
# Fail fast on any SLO violation
perfsage.slo.enabled=true
perfsage.slo.exit.on.failure=true

# Generate machine-readable reports
perfsage.slo.report.format=json
perfsage.slo.report.dir=${user.dir}/ci-reports

# SLOs for CI validation
perfsage.slo.ci.name=CI Response Time
perfsage.slo.ci.unit=ms
perfsage.slo.ci.operator=lte
perfsage.slo.ci.threshold=1000

perfsage.slo.cierr.name=CI Error Rate
perfsage.slo.cierr.unit=percent
perfsage.slo.cierr.operator=lte
perfsage.slo.cierr.threshold=0.1
```

### GitHub Actions Workflow Example

```yaml
name: Performance Tests

on:
  push:
    branches: [main]
  pull_request:
    branches: [main]

jobs:
  performance:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          java-version: '17'
          distribution: 'temurin'

      - name: Download JMeter
        run: |
          wget https://archive.apache.org/dist/jmeter/binaries/apache-jmeter-5.6.3.tgz
          tar -xzf apache-jmeter-5.6.3.tgz

      - name: Build Reveal Listener
        run: |
          cd perfsage-slo-reporter
          mvn -B package
          VERSION=$(mvn -q -DforceStdout help:evaluate -Dexpression=project.version)
          cp "target/perfsage-slo-reporter-${VERSION}.jar" ../apache-jmeter-5.6.3/lib/ext/

      - name: Run Performance Tests
        run: |
          cd apache-jmeter-5.6.3
          bin/jmeter -n -t ../perf-tests.jmx -l results.jtl -q ../user.properties

      - name: Upload Results
        uses: actions/upload-artifact@v4
        with:
          name: performance-results
          path: apache-jmeter-5.6.3/ci-reports/
```

---

## Sample JMeter Test Plan Structure

```xml
<?xml version="1.0" encoding="UTF-8"?>
<jmeterTestPlan>
  <hashTree>
    <TestPlan guiclass="TestPlanGui" testclass="TestPlan" testname="PerfSage Demo">
      <stringProp name="TestPlan.user_define_classpath"></stringProp>
    </TestPlan>
    <hashTree>
      <!-- Thread Group -->
      <ThreadGroup guiclass="ThreadGroupGui" testclass="ThreadGroup" testname="Users">
        <elementProp name="ThreadGroup.main_controller" guiclass="LoopControlPanel" testclass="LoopController">
          <boolProp name="LoopController.continue_forever">false</boolProp>
          <stringProp name="LoopController.loops">100</stringProp>
        </elementProp>
        <stringProp name="ThreadGroup.num_threads">10</stringProp>
        <stringProp name="ThreadGroup.ramp_time">5</stringProp>
      </ThreadGroup>
      <hashTree>
        <!-- HTTP Request Sampler -->
        <HTTPSamplerProxy guiclass="HttpSampleGui" testclass="HTTPSamplerProxy" testname="Get Homepage">
          <stringProp name="HTTPSampler.domain">example.com</stringProp>
          <stringProp name="HTTPSampler.port">80</stringProp>
          <stringProp name="HTTPSampler.path">/</stringProp>
          <stringProp name="HTTPSampler.method">GET</stringProp>
        </HTTPSamplerProxy>
        <hashTree/>

        <!-- Reveal Listener for JMeter -->
        <BackendListener guiclass="BackendListenerGui" testclass="BackendListener" testname="Reveal Listener">
          <elementProp name="arguments" elementType="Arguments" guiclass="ArgumentsPanel" testclass="Arguments">
            <collectionProp name="Arguments.arguments">
              <elementProp name="outputDir" elementType="Argument">
                <stringProp name="Argument.name">outputDir</stringProp>
                <stringProp name="Argument.value">reports</stringProp>
                <stringProp name="Argument.metadata">=</stringProp>
              </elementProp>
            </collectionProp>
          </elementProp>
          <stringProp name="classname">com.perfsage.jmeter.RevealListener</stringProp>
        </BackendListener>
        <hashTree/>
      </hashTree>
    </hashTree>
  </hashTree>
</jmeterTestPlan>
```

---

## Interpreting Results

### Sample Report Output (JSON)

Trimmed from a real run (JMeter 5.6.3, live push to a Reveal stub, SignalPilot stub):

```json
{
  "version": "1.1.0",
  "configName": "perfsage.yaml (/work/perfsage.yaml)",
  "totalSamples": 99867,
  "totalErrors": 982,
  "aggregateErrorRate": 0.9833077993731663,
  "allSlosPassed": true,
  "sloEvaluations": [
    {
      "sloId": "items-p95",
      "metricType": "RESPONSE_TIME",
      "target": 250.0,
      "unit": "ms",
      "operator": "LTE",
      "actualValue": 20.0,
      "passed": true,
      "critical": false,
      "skipped": false,
      "aiHint": "p95 for 'GET /api/items/{id}' is 20.00 ms (meets lte 250.00, steady-state window) -> pass.",
      "label": "GET /api/items/{id}",
      "percentileMethod": "nearest-rank",
      "window": "steady-state",
      "source": "perfsage.yaml"
    },
    "... one object per SLO ..."
  ],
  "run": {
    "runId": "01MAFJ9S5CMFY79ATWTTTPTKCA",
    "project": "shop-e2e",
    "environment": "local",
    "scenario": "smoke-20u",
    "sloSource": "perfsage.yaml (/work/perfsage.yaml)",
    "releaseAtStart": "1.4.2"
  },
  "reveal": {
    "liveRunId": "lr-01MAFJ9S5CMFY79ATWTTTPTKCA",
    "reportId": "rpt-lr-01MAFJ9S5CMFY79ATWTTTPTKCA",
    "drained": true,
    "recordsOffered": 99867,
    "recordsDropped": 0,
    "framesSent": 60,
    "retries": 7
  },
  "signalPilot": {
    "url": "http://127.0.0.1:28082",
    "runId": "01MAFJ9S5CMFY79ATWTTTPTKCA",
    "analysisId": "an-01MAFJ9S5CMFY79ATWTTTPTKCA"
  }
}
```
