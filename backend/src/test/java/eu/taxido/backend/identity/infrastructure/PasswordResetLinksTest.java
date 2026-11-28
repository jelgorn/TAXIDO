package eu.taxido.backend.identity.infrastructure;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class PasswordResetLinksTest {
    @Test void onlyExplicitBareHttpsOriginsCanIssueLinks() {
        for (String origin : new String[]{"http://sandbox.taxido.eu", "https://sandbox.taxido.eu/", "https://user@sandbox.taxido.eu",
                "https://sandbox.taxido.eu?next=evil", "https://sandbox.taxido.eu#evil", "https://sandbox.taxido.eu:443"}) {
            assertThatThrownBy(() -> new PasswordResetLinks(origin)).isInstanceOf(IllegalArgumentException.class);
        }
        var missing = new PasswordResetLinks("");
        assertThat(missing.available()).isFalse();
        assertThatThrownBy(() -> missing.link("t".repeat(43))).isInstanceOf(eu.taxido.backend.identity.application.IdentityException.class);
        assertThat(new PasswordResetLinks("https://sandbox.taxido.eu").link("t".repeat(43)))
                .isEqualTo("https://sandbox.taxido.eu/nove-heslo#token="+"t".repeat(43));
    }
}
