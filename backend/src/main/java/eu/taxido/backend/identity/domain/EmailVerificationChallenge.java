package eu.taxido.backend.identity.domain;

import java.time.Instant;
import java.util.UUID;

public record EmailVerificationChallenge(UUID id, byte[] tokenHash, Instant expiresAt,
        Instant consumedAt, int failedAttempts, int sendAttempts, Instant nextAttemptAt,
        Instant lastSentAt, Instant issuedAt, Instant lastRequestedAt, Instant windowExpiresAt) {
    /** Twice what one source may try, so that a stranger cannot use up the code of its owner. */
    public static final int MAX_FAILURES = 10;

    public boolean exhausted() { return failedAttempts >= MAX_FAILURES; }
    @Override public String toString() { return "EmailVerificationChallenge[redacted]"; }
}
