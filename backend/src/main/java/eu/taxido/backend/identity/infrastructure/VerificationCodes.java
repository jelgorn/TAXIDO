package eu.taxido.backend.identity.infrastructure;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import eu.taxido.backend.identity.application.IdentityException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class VerificationCodes {
    private final SecureRandom random = new SecureRandom();
    private final byte[] key;

    public VerificationCodes(@Value("${taxido.identity.verification.hmac-secret:}") String secret) {
        if (secret.isBlank()) { key = null; return; }
        try { key = Base64.getUrlDecoder().decode(secret); }
        catch (IllegalArgumentException exception) { throw new IllegalArgumentException("Verification HMAC key must be base64url encoded"); }
        if (key.length < 32) throw new IllegalArgumentException("Verification HMAC key requires at least 32 random bytes");
    }

    public boolean available() { return key != null; }
    public void requireAvailable() {
        if (!available()) throw new IdentityException(HttpStatus.SERVICE_UNAVAILABLE, "VERIFICATION_UNAVAILABLE", "Email verification is unavailable.");
    }
    public String generate() { return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000)); }
    public byte[] hash(UUID account, UUID challenge, String code) {
        requireAvailable();
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(("TAXIDO:EMAIL_VERIFICATION:v1:" + account + ":" + challenge + ":" + code).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) { throw new IllegalStateException("HmacSHA256 is required", exception); }
    }
}
