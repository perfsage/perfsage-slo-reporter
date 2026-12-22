package com.perfsage.jmeter.slo;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;

/**
 * The {@code perfsage.slo.*} JMeter properties documented since SLO Reporter 0.1
 * ({@code samples/slo.properties}).
 * <p>
 * A rule is {@code perfsage.slo.<rule>.<key>} with keys {@code name}, {@code unit}
 * ({@code ms}, {@code s}, {@code percent}, {@code tps}, {@code count}), {@code operator},
 * {@code threshold}, {@code percentile} and, since 1.0, {@code label} (default {@code *}),
 * {@code method} (default {@code nearest-rank}) and {@code window} (default {@code full}).
 * Global keys: {@code enabled}, {@code report.format}, {@code report.dir}, {@code exit.on.failure}.
 */
public record LegacySloProperties(boolean enabled, Set<String> formats, String reportDir, boolean exitOnFailure,
                                  List<SloDefinition> rules) {

    public static final String PREFIX = "perfsage.slo.";
    private static final Set<String> GLOBAL_KEYS = Set.of("enabled", "report.format", "report.dir", "exit.on.failure");
    private static final Set<String> RULE_KEYS =
            Set.of("name", "unit", "operator", "threshold", "percentile", "label", "method", "window");

    public static LegacySloProperties parse(Properties props) {
        boolean enabled = bool(props, PREFIX + "enabled", true);
        boolean exit = bool(props, PREFIX + "exit.on.failure", false);
        String dir = props.getProperty(PREFIX + "report.dir");
        dir = dir == null || dir.isBlank() ? null : dir.trim();
        Set<String> formats = new LinkedHashSet<>();
        String fmt = props.getProperty(PREFIX + "report.format");
        if (fmt != null && !fmt.isBlank()) {
            for (String f : fmt.split(",")) {
                String v = f.trim().toLowerCase(Locale.ROOT);
                if (v.equals("md")) {
                    v = "markdown";
                }
                if (!Set.of("html", "json", "markdown", "pdf").contains(v)) {
                    throw new IllegalArgumentException("Unsupported report format '" + f.trim() + "' in "
                            + PREFIX + "report.format=" + fmt + "; supported: html, json, markdown, pdf");
                }
                formats.add(v);
            }
        }

        Set<String> ruleNames = new TreeSet<>();
        for (String key : props.stringPropertyNames()) {
            if (!key.startsWith(PREFIX)) {
                continue;
            }
            String rest = key.substring(PREFIX.length());
            if (GLOBAL_KEYS.contains(rest)) {
                continue;
            }
            int dot = rest.lastIndexOf('.');
            if (dot > 0 && RULE_KEYS.contains(rest.substring(dot + 1))) {
                ruleNames.add(rest.substring(0, dot));
            }
        }
        List<SloDefinition> rules = new ArrayList<>();
        for (String rule : ruleNames) {
            rules.add(rule(props, rule));
        }
        return new LegacySloProperties(enabled, formats, dir, exit, List.copyOf(rules));
    }

    private static SloDefinition rule(Properties props, String rule) {
        String base = PREFIX + rule + ".";
        String thresholdRaw = props.getProperty(base + "threshold");
        if (thresholdRaw == null || thresholdRaw.isBlank()) {
            throw new IllegalArgumentException("SLO rule '" + rule + "' has no " + base + "threshold");
        }
        double threshold;
        try {
            threshold = Double.parseDouble(thresholdRaw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid number in " + base + "threshold=" + thresholdRaw, e);
        }
        String unit = props.getProperty(base + "unit", "ms").trim().toLowerCase(Locale.ROOT);
        String percentileRaw = props.getProperty(base + "percentile");
        double percentile = 0;
        if (percentileRaw != null && !percentileRaw.isBlank()) {
            try {
                percentile = Double.parseDouble(percentileRaw.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid number in " + base + "percentile=" + percentileRaw, e);
            }
        }
        SloMetric metric = switch (unit) {
            case "ms", "s" -> percentileRaw == null || percentileRaw.isBlank()
                    ? SloMetric.LATENCY_MEAN : SloMetric.LATENCY_PERCENTILE;
            case "percent" -> SloMetric.ERROR_RATE_PCT;
            case "tps" -> SloMetric.THROUGHPUT_RPS;
            case "count" -> SloMetric.ERROR_COUNT;
            default -> throw new IllegalArgumentException("Unsupported unit '" + unit + "' in " + base
                    + "unit; supported: ms, s, percent, tps, count");
        };
        if (unit.equals("s")) {
            threshold *= 1000.0;
        }
        Comparison cmp;
        PercentileMethod method;
        SloWindow window;
        try {
            cmp = Comparison.parse(props.getProperty(base + "operator", "lte"));
            method = PercentileMethod.fromYaml(props.getProperty(base + "method", "nearest-rank"));
            window = SloWindow.fromYaml(props.getProperty(base + "window", "full"));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("SLO rule '" + rule + "' (" + base + "*): " + e.getMessage(), e);
        }
        String name = props.getProperty(base + "name");
        String id = name == null || name.isBlank() ? rule : name.trim();
        String label = props.getProperty(base + "label", "*").trim();
        return new SloDefinition(id, label, metric, percentile, threshold, cmp, method, window, false, null,
                "perfsage.slo properties");
    }

    private static boolean bool(Properties props, String key, boolean def) {
        String v = props.getProperty(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        String t = v.trim().toLowerCase(Locale.ROOT);
        if (t.equals("true")) {
            return true;
        }
        if (t.equals("false")) {
            return false;
        }
        throw new IllegalArgumentException("Invalid boolean in " + key + "=" + v + "; expected true or false");
    }
}
