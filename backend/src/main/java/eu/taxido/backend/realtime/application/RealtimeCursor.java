package eu.taxido.backend.realtime.application;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class RealtimeCursor {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final int POSITION_BYTES = 17;
    private static final int TOKEN_BYTES = POSITION_BYTES + 32;
    private final SecretKeySpec key;

    RealtimeCursor(String encodedKey) {
        byte[] decoded = DECODER.decode(encodedKey);
        if (decoded.length < 32) throw new IllegalArgumentException("Realtime cursor key must contain at least 32 bytes");
        key = new SecretKeySpec(decoded, "HmacSHA256");
    }

    String issue(RealtimeReplay.RecipientScope scope, UUID epoch, long position, Instant now) {
        var buffer = ByteBuffer.allocate(TOKEN_BYTES);
        buffer.put((byte) 1).putLong(position).putLong(now.plusSeconds(600).getEpochSecond());
        buffer.put(sign(scope, epoch, Arrays.copyOf(buffer.array(), POSITION_BYTES)));
        return ENCODER.encodeToString(buffer.array());
    }

    long validate(String token, RealtimeReplay.RecipientScope scope, UUID epoch, Instant now) {
        if (token == null || token.length() != 66) return -1;
        byte[] bytes;
        try {
            bytes = DECODER.decode(token);
        } catch (IllegalArgumentException invalid) {
            return -1;
        }
        if (bytes.length != TOKEN_BYTES || !ENCODER.encodeToString(bytes).equals(token)
                || !MessageDigest.isEqual(Arrays.copyOfRange(bytes, POSITION_BYTES, TOKEN_BYTES),
                    sign(scope, epoch, Arrays.copyOf(bytes, POSITION_BYTES)))) return -1;
        var buffer = ByteBuffer.wrap(bytes);
        if (buffer.get() != 1) return -1;
        long position = buffer.getLong();
        return buffer.getLong() > now.getEpochSecond() ? position : -1;
    }

    private byte[] sign(RealtimeReplay.RecipientScope scope, UUID epoch, byte[] bytes) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(("taxido/realtime/cursor/" + epoch + "/" + scope.account() + "/" + scope.role() + "/" + scope.session() + "/")
                    .getBytes(StandardCharsets.US_ASCII));
            return mac.doFinal(bytes);
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Realtime cursor signing unavailable", error);
        }
    }
}
