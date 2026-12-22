package com.perfsage.jmeter.slo;

import java.util.Locale;

/** Which part of the run an SLO is evaluated on ({@code window} in {@code perfsage.yaml}). */
public enum SloWindow {
    /** After the detected warmup, using the same rule as Reveal. */
    STEADY_STATE("steady-state"),
    /** Every sample from the first request to the end of the last response. */
    FULL("full");

    private final String yamlName;

    SloWindow(String yamlName) {
        this.yamlName = yamlName;
    }

    public String yamlName() {
        return yamlName;
    }

    public static SloWindow fromYaml(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (SloWindow w : values()) {
            if (w.yamlName.equals(v)) {
                return w;
            }
        }
        throw new IllegalArgumentException("Unknown SLO window '" + value + "'; expected steady-state or full");
    }
}
