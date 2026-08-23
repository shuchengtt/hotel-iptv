package com.example.iptv.legacy.data;

import java.io.IOException;

public final class TerminalApiException extends IOException {
    private final String code;

    public TerminalApiException(String code, String message) {
        super(message);
        this.code = code;
    }

    public TerminalApiException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    public boolean isRetryable() {
        return "NET-01".equals(code);
    }
}
