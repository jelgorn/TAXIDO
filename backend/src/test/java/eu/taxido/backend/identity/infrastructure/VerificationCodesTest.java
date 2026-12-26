package eu.taxido.backend.identity.infrastructure;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class VerificationCodesTest {
    private String key() { return Base64.getUrlEncoder().withoutPadding().encodeToString(new SecureRandom().generateSeed(32)); }
    @Test void codesAreSixAsciiDigitsAndMacIsBoundToKeyRegistrationAndEmail() {
        String secret=key(); var codes=new VerificationCodes(secret);
        for(int i=0;i<100;i++) assertThat(codes.generate()).matches("[0-9]{6}");
        UUID registration=UUID.randomUUID(); String email="owner@example.test";
        byte[] hash=codes.hash(registration,email,"004281");
        assertThat(hash).hasSize(32).isEqualTo(new VerificationCodes(secret).hash(registration,email,"004281"));
        assertThat(hash).isNotEqualTo(codes.hash(UUID.randomUUID(),email,"004281"));
        assertThat(hash).isNotEqualTo(codes.hash(registration,"other@example.test","004281"));
        assertThat(hash).isNotEqualTo(new VerificationCodes(key()).hash(registration,email,"004281"));
    }
    @Test void missingKeyDisablesVerificationAndInvalidKeysFailClosedWithoutTheirValue() {
        var codes=new VerificationCodes(""); assertThat(codes.available()).isFalse();
        assertThatThrownBy(codes::requireAvailable).isInstanceOf(eu.taxido.backend.identity.application.IdentityException.class);
        assertThatThrownBy(()->new VerificationCodes("not a key")).isInstanceOf(IllegalArgumentException.class).hasMessageNotContaining("not a key");
        assertThatThrownBy(()->new VerificationCodes("YQ")).isInstanceOf(IllegalArgumentException.class);
    }
}
