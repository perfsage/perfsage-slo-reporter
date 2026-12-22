package com.perfsage.jmeter.reveal;

import java.security.SecureRandom;

/** ULID (48-bit millisecond timestamp + 80 random bits, Crockford base32), the recommended {@code run_id}. */
public final class Ulid {

    private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ulid() {
    }

    public static String next() {
        return at(System.currentTimeMillis());
    }

    static String at(long epochMs) {
        char[] out = new char[26];
        long t = epochMs;
        for (int i = 9; i >= 0; i--) {
            out[i] = ALPHABET[(int) (t & 31)];
            t >>>= 5;
        }
        byte[] rnd = new byte[10];
        RANDOM.nextBytes(rnd);
        long hi = 0;
        long lo = 0;
        for (int i = 0; i < 5; i++) {
            hi = (hi << 8) | (rnd[i] & 0xFF);
            lo = (lo << 8) | (rnd[i + 5] & 0xFF);
        }
        for (int i = 17; i >= 10; i--) {
            out[i] = ALPHABET[(int) (hi & 31)];
            hi >>>= 5;
        }
        for (int i = 25; i >= 18; i--) {
            out[i] = ALPHABET[(int) (lo & 31)];
            lo >>>= 5;
        }
        return new String(out);
    }
}
