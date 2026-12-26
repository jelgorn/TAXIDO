package eu.taxido.backend.identity.application;

import java.time.Duration;

import org.springframework.http.HttpStatus;

public class IdentityException extends RuntimeException {

    private final HttpStatus status;
    private final String code;
    private final Duration retryAfter;

    public IdentityException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    private IdentityException(HttpStatus status, String code, String message, Duration retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public static IdentityException rateLimited(Duration retryAfter) {
        return new IdentityException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many attempts. Try again later.", retryAfter);
    }

    /** Null when the refusal does not know when to try again. */
    public Duration retryAfter() {
        return retryAfter;
    }

    public HttpStatus status() {
        return status;
    }

    public String code() {
        return code;
    }
}
