package eu.taxido.customer.core.model

import java.time.Instant
import java.util.UUID

enum class Role { CUSTOMER, DRIVER, ADMIN }

data class Identity(val accountId: UUID, val email: String, val roles: Set<Role>) {
    override fun toString() = "Identity[redacted]"
}

// Deliberately not data classes: generated toString/copy must not expose credentials.
class Tokens(val access: String, val expiresAt: Instant, val refresh: String, val refreshExpiresAt: Instant) {
    override fun toString() = "Tokens[redacted]"
}
