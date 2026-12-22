package com.perfsage.jmeter.config;

import com.perfsage.jmeter.slo.SloDefinition;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * The parts of a {@code perfsage.yaml} (schema 0.1) the listener uses.
 *
 * @param sha256 hex SHA-256 of the file bytes, used for {@code slo_ref}
 */
public record PerfsageProject(Path file, String sha256, String project, List<Scenario> scenarios,
                              List<Environment> environments, List<SloDefinition> slos, String revealUrl,
                              String signalPilotNamespace, String signalPilotPrometheusUrl) {

    public record Scenario(String name, String description, String tool, String plan, Map<String, Object> loadProfile) {
    }

    public record Environment(String name, String baseUrl, String k8sContext, String k8sNamespace,
                              List<String> k8sWorkloads, VersionProbeSpec versionProbe) {
    }

    public record VersionProbeSpec(String url, String jsonPath) {
    }

    /** The environment called {@code name}; an explicit error listing the known names otherwise. */
    public Environment environment(String name) {
        for (Environment e : environments) {
            if (e.name().equals(name)) {
                return e;
            }
        }
        throw new PerfsageConfigException("Environment '" + name + "' is not defined in " + file
                + "; defined environments: " + environments.stream().map(Environment::name).toList());
    }

    /** The scenario called {@code name}; an explicit error listing the known names otherwise. */
    public Scenario scenario(String name) {
        for (Scenario s : scenarios) {
            if (s.name().equals(name)) {
                return s;
            }
        }
        throw new PerfsageConfigException("Scenario '" + name + "' is not defined in " + file
                + "; defined scenarios: " + scenarios.stream().map(Scenario::name).toList());
    }
}
