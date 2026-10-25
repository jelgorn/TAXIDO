package eu.taxido.backend.identity.domain;

import java.time.Instant;
import java.util.UUID;

public record EmailVerificationChallenge(UUID id, byte[] tokenHash, Instant expiresAt,
        Instant consumedAt, int failedAttempts, int sendAttempts, Instant nextAttemptAt,
        Instant lastSentAt, Instant issuedAt, Instant lastRequestedAt, Instant windowExpiresAt) {
    @Override public String toString() { return "EmailVerificationChallenge[redacted]"; }
}
