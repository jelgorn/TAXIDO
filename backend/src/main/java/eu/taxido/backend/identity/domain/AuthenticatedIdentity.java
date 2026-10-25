package eu.taxido.backend.identity.domain;

import java.security.Principal;
import java.util.Set;
import java.util.UUID;

public record AuthenticatedIdentity(UUID accountId, UUID sessionId, String email,
                                    Set<AccountRole> roles) implements Principal {
    public AuthenticatedIdentity {
        roles = Set.copyOf(roles);
    }

    @Override
    public String getName() {
        return accountId.toString();
    }
}
