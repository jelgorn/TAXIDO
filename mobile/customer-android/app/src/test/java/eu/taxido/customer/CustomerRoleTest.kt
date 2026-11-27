package eu.taxido.customer

import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.Role
import eu.taxido.customer.core.network.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CustomerRoleTest {
    @Test fun customerCanUseWorkspaceWithAdditionalRolesButDriverAndAdminOnlyCannot() = runTest {
        for (roles in listOf(setOf(Role.CUSTOMER), setOf(Role.CUSTOMER, Role.DRIVER, Role.ADMIN), setOf(Role.DRIVER), setOf(Role.ADMIN))) {
            val api = CustomerApi().apply { identity = customer.copy(roles = roles) }
            val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
            if (Role.CUSTOMER in roles) {
                assertEquals(SessionStatus.AUTHENTICATED, auth.state.value.status)
                auth.request("GET", "/api/v1/customers/me")
            } else {
                assertEquals(SessionStatus.ROLE_DENIED, auth.state.value.status)
                try { auth.request("GET", "/api/v1/customers/me"); fail() }
                catch (error: AuthException) { assertEquals(Failure.FORBIDDEN, error.failure) }
                assertEquals(0, api.reads)
            }
        }
    }
    @Test fun resumeHidesWorkspaceUntilLiveIdentityReturnsAndRevokedCustomerCannotReadProfile() = runTest {
        val api = CustomerApi(); val auth = AuthRepository(api, MemorySession()); auth.login(customer.email, "synthetic-password")
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        api.onMe = { entered.complete(Unit); release.await() }
        val resume = async { auth.revalidate() }; entered.await()
        assertEquals(SessionStatus.REVALIDATING, auth.state.value.status)
        assertNull(auth.state.value.identity)
        try { auth.request("GET", "/api/v1/customers/me"); fail() } catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
        api.identity = customer.copy(roles = setOf(Role.DRIVER)); release.complete(Unit); resume.await()
        assertEquals(SessionStatus.ROLE_DENIED, auth.state.value.status)
        assertEquals(0, api.mutations)
    }
}
