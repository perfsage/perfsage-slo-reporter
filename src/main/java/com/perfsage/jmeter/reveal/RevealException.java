package com.perfsage.jmeter.reveal;

import java.io.IOException;

/**
 * A failed request to Reveal or SignalPilot. {@link #status()} is 0 for network failures.
 * Messages carry the method, the redacted URL and the response status, never a token.
 */
public final class RevealException extends IOException {

    private final int status;
    private final long retryAfterMs;

    public RevealException(String message, int status, long retryAfterMs, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.retryAfterMs = retryAfterMs;
    }

    /** HTTP status, or 0 when no response arrived. */
    public int status() {
        return status;
    }

    /** Delay requested by {@code Retry-After}, or -1. */
    public long retryAfterMs() {
        return retryAfterMs;
    }

    /** Network failures, 408, 429 and 5xx are worth retrying; other statuses will not change on retry. */
    public boolean retryable() {
        return status == 0 || status == 408 || status == 429 || status >= 500;
    }
}
