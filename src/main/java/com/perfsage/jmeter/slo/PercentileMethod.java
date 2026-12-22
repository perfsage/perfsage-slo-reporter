package com.perfsage.jmeter.slo;

import java.util.Locale;

/**
 * Percentile definitions accepted in {@code perfsage.yaml} ({@code percentile_method}).
 * See {@code docs/percentiles.md} for the exact formulas and accuracy.
 */
public enum PercentileMethod {
    /** The value at 1-based rank {@code ceil(p/100 * n)}. */
    NEAREST_RANK("nearest-rank"),
    /** Linear interpolation between closest ranks ({@code PERCENTILE_CONT}, numpy default). */
    LINEAR("linear"),
    /** Reveal's log-linear sketch (0.5 % relative accuracy) with {@code PERCENTILE_CONT} interpolation. */
    DDSKETCH("ddsketch");

    private final String yamlName;

    PercentileMethod(String yamlName) {
        this.yamlName = yamlName;
    }

    public String yamlName() {
        return yamlName;
    }

    public static PercentileMethod fromYaml(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (PercentileMethod m : values()) {
            if (m.yamlName.equals(v)) {
                return m;
            }
        }
        throw new IllegalArgumentException("Unknown percentile method '" + value
                + "'; expected one of nearest-rank, linear, ddsketch");
    }
}
