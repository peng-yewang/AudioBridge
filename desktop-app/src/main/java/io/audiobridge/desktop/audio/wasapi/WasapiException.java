package io.audiobridge.desktop.audio.wasapi;

import java.util.Locale;
import java.util.Objects;

public final class WasapiException extends RuntimeException {
    private final String operation;
    private final int hresult;

    public WasapiException(String operation, int hresult) {
        super(formatMessage(operation, hresult));
        this.operation = Objects.requireNonNull(operation, "Operation must not be null");
        this.hresult = hresult;
    }

    public String operation() {
        return operation;
    }

    public int hresult() {
        return hresult;
    }

    private static String formatMessage(String operation, int hresult) {
        return String.format(
                Locale.ROOT,
                "%s failed with HRESULT 0x%08X",
                Objects.requireNonNull(operation, "Operation must not be null"),
                hresult
        );
    }
}
