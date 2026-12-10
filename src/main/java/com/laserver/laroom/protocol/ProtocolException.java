package com.laserver.laroom.protocol;

public final class ProtocolException extends RuntimeException {
    public enum Reason { MALFORMED, UNSUPPORTED_VERSION }

    private final Reason reason;

    ProtocolException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
