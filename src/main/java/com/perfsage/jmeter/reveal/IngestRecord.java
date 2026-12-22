package com.perfsage.jmeter.reveal;

/**
 * One request in the {@code perfsage.ingest/0} format (perfsage-spec protocols.md section 1).
 * Negative optional numbers and null or empty optional strings are omitted when encoded.
 *
 * @param t   request start, Unix epoch milliseconds
 * @param e   elapsed time in milliseconds
 * @param l   label
 * @param s   success
 * @param c   response code
 * @param m   failure message (written for failed requests only)
 * @param b   bytes received
 * @param sb  bytes sent
 * @param u   active users on this generator
 * @param tid thread or virtual-user id
 * @param g   load generator id
 * @param lat time to first byte, milliseconds
 * @param con connect time, milliseconds
 */
public record IngestRecord(long t, long e, String l, boolean s, String c, String m, long b, long sb, int u,
                           String tid, String g, long lat, long con) {
}
