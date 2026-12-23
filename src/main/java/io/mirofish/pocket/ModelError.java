package io.mirofish.pocket;

import java.io.IOException;

/** A failed model request. The message is shown to the user as it is. */
final class ModelError extends IOException {
    enum Kind { AUTH, MISSING, QUOTA, BUSY, SERVER, TIMEOUT, NETWORK, CERTIFICATE, REJECTED, TRUNCATED, EMPTY, BLOCKED, FORMAT, CANCELLED }

    final Kind kind;
    final int status;
    final long retryAfterMs;

    ModelError(Kind kind, String message) { this(kind, -1, -1, message); }

    ModelError(Kind kind, int status, long retryAfterMs, String message) {
        super(message);
        this.kind = kind;
        this.status = status;
        this.retryAfterMs = retryAfterMs;
    }

    boolean retryable() {
        return kind == Kind.BUSY || kind == Kind.SERVER || kind == Kind.TIMEOUT || kind == Kind.NETWORK;
    }

    /** The service answered, but without a text to use. Asking again may help. */
    boolean textless() { return kind == Kind.EMPTY || kind == Kind.BLOCKED; }

    ModelError with(String suffix) { return new ModelError(kind, status, retryAfterMs, getMessage() + suffix); }

    static ModelError cancelled() { return new ModelError(Kind.CANCELLED, "已停止等待。"); }
}
