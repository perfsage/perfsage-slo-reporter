package com.perfsage.jmeter.slo;

import java.util.Locale;

/** How an SLO's actual value is compared with its threshold: the SLO passes when {@code actual <op> threshold}. */
public enum Comparison {
    LTE, GTE, LT, GT, EQ;

    public boolean passes(double actual, double threshold) {
        if (Double.isNaN(actual)) {
            return false;
        }
        return switch (this) {
            case LTE -> actual <= threshold;
            case GTE -> actual >= threshold;
            case LT -> actual < threshold;
            case GT -> actual > threshold;
            case EQ -> Math.abs(actual - threshold) < 0.001;
        };
    }

    /** Accepts {@code lte, gte, lt, gt, eq} and the symbols {@code <=, >=, <, >, =} in any case. */
    public static Comparison parse(String raw) {
        String v = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        return switch (v) {
            case "LTE", "<=" -> LTE;
            case "GTE", ">=" -> GTE;
            case "LT", "<" -> LT;
            case "GT", ">" -> GT;
            case "EQ", "=", "==" -> EQ;
            default -> throw new IllegalArgumentException("Unknown comparison '" + raw
                    + "'; expected one of lte, gte, lt, gt, eq");
        };
    }
}
