package com.perfsage.jmeter.config;

/** A {@code perfsage.yaml} that cannot be read or does not match the 0.1 schema. */
public class PerfsageConfigException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PerfsageConfigException(String message) {
        super(message);
    }

    public PerfsageConfigException(String message, Throwable cause) {
        super(message, cause);
    }
}
