package com.example.iptv.legacy.data;

import java.io.IOException;

public final class TerminalApiException extends IOException {
    private final String code;
    private final boolean retryable;
    private final String diagnosticCode;
    private final String diagnosticMessage;

    public TerminalApiException(String code, String message) {
        this(code, message, null, "NET-01".equals(code), null, null);
    }

    public TerminalApiException(String code, String message, Throwable cause) {
        this(code, message, cause, "NET-01".equals(code), null, null);
    }

    public TerminalApiException(String code, String message, boolean retryable,
                                String diagnosticCode, String diagnosticMessage) {
        this(code, message, null, retryable, diagnosticCode, diagnosticMessage);
    }

    private TerminalApiException(String code, String message, Throwable cause, boolean retryable,
                                 String diagnosticCode, String diagnosticMessage) {
        super(message, cause);
        this.code = code;
        this.retryable = retryable;
        this.diagnosticCode = diagnosticCode;
        this.diagnosticMessage = diagnosticMessage;
    }

    public String getCode() {
        return code;
    }

    public String getDiagnosticCode() { return diagnosticCode; }

    public String getDiagnosticMessage() { return diagnosticMessage; }

    public boolean isRetryable() {
        return retryable;
    }
}
