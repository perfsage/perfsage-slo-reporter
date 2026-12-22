package com.perfsage.jmeter.reveal;

/** Writes {@link IngestRecord}s as NDJSON lines without allocating intermediate objects. */
public final class IngestEncoder {

    /** Substituted for empty JMeter labels, because the protocol requires a non-empty {@code l}. */
    public static final String EMPTY_LABEL = "(empty label)";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private IngestEncoder() {
    }

    public static void append(StringBuilder sb, IngestRecord r) {
        sb.append("{\"t\":").append(r.t());
        sb.append(",\"e\":").append(Math.max(0, r.e()));
        sb.append(",\"l\":");
        string(sb, r.l() == null || r.l().isEmpty() ? EMPTY_LABEL : r.l());
        sb.append(",\"s\":").append(r.s());
        optString(sb, "c", r.c());
        if (!r.s()) {
            optString(sb, "m", r.m());
        }
        optLong(sb, "b", r.b());
        optLong(sb, "sb", r.sb());
        optLong(sb, "u", r.u());
        optString(sb, "tid", r.tid());
        optString(sb, "g", r.g());
        optLong(sb, "lat", r.lat());
        optLong(sb, "con", r.con());
        sb.append("}\n");
    }

    private static void optLong(StringBuilder sb, String key, long v) {
        if (v >= 0) {
            sb.append(",\"").append(key).append("\":").append(v);
        }
    }

    private static void optString(StringBuilder sb, String key, String v) {
        if (v != null && !v.isEmpty()) {
            sb.append(",\"").append(key).append("\":");
            string(sb, v);
        }
    }

    static void string(StringBuilder sb, String v) {
        sb.append('"');
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (ch < 0x20 || ch == 0x2028 || ch == 0x2029) {
                        sb.append("\\u").append(HEX[(ch >> 12) & 0xF]).append(HEX[(ch >> 8) & 0xF])
                                .append(HEX[(ch >> 4) & 0xF]).append(HEX[ch & 0xF]);
                    } else {
                        sb.append(ch);
                    }
                }
            }
        }
        sb.append('"');
    }
}
