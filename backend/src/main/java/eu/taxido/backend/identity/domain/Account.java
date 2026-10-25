package eu.taxido.backend.identity.domain;

import java.util.Locale;
import java.util.UUID;

public record Account(UUID id, String email, State state, String passwordHash) {

    public boolean hasPassword() { return passwordHash != null; }

    public enum State { PENDING_VERIFICATION, ACTIVE, DISABLED }

    public static String normalizeEmail(String email) {
        return email == null ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    @Override
    public String toString() {
        return "Account[id=" + id + ", state=" + state + "]";
    }
}
