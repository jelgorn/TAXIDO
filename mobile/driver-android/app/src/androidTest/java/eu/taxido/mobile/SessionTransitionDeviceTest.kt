package eu.taxido.mobile

import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.auth.LogoutResult
import eu.taxido.mobile.core.auth.SessionStatus
import eu.taxido.mobile.core.model.Identity
import eu.taxido.mobile.core.model.Role
import eu.taxido.mobile.core.model.Tokens
import eu.taxido.mobile.core.network.AuthApi
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.core.network.OfferQuery
import eu.taxido.mobile.core.security.AndroidAtomicBlob
import eu.taxido.mobile.core.security.AndroidSecretKeyProvider
import eu.taxido.mobile.core.security.EncryptedSessionStore
import eu.taxido.mobile.core.security.Recovery
import eu.taxido.mobile.core.security.SessionStore
import eu.taxido.mobile.core.security.StoredRefresh
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The host stops this process at a named barrier before running the probe in a new process. */
class SessionTransitionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val accountA = Identity(UUID(0, 1), "a@example.test", setOf(Role.DRIVER))
    private val accountB = Identity(UUID(0, 2), "b@example.test", setOf(Role.DRIVER))

    private fun tokens(index: Int) = Tokens("a".repeat(42) + index, Instant.now().plusSeconds(900),
        "r".repeat(42) + index, Instant.now().plusSeconds(3_600))

    private inner class FixtureApi : AuthApi {
        val refreshInputs = mutableListOf<String>()
        var beforeRefresh: () -> Unit = {}
        var beforeLoginB: () -> Unit = {}
        var beforeLogout: (String) -> Unit = {}
        override suspend fun login(email: String, password: String, epoch: Long): Tokens =
            if (email == accountA.email) tokens(1) else { beforeLoginB(); tokens(3) }
        override suspend fun me(access: String, epoch: Long): Identity =
            if (access.last() in "12") accountA else accountB
        override suspend fun refresh(token: String, epoch: Long): Tokens {
            refreshInputs += token
            beforeRefresh()
            return if (token.last() in "12") tokens(2) else tokens(4)
        }
        override suspend fun logout(refresh: String, epoch: Long) { beforeLogout(refresh) }
        override suspend fun request(method: String, path: String, body: String?, access: String, epoch: Long, query: OfferQuery?): String =
            throw AuthException(Failure.UNAUTHORIZED)
        override fun cancelBefore(epoch: Long) = Unit
    }

    private fun signal(value: String) {
        instrumentation.sendStatus(2, Bundle().apply {
            putString("session_gate", "$value:${Process.myPid()}")
        })
    }

    private fun hold(scenario: String): Nothing {
        signal("held:$scenario")
        CountDownLatch(1).await(45, TimeUnit.SECONDS)
        error("Host did not stop the process at $scenario")
    }

    @Test fun processBoundary() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val run = args.getString("session_gate_id")
        assumeTrue("Requires external process orchestrator", run != null)
        requireNotNull(run)
        require(run.matches(Regex("[a-f0-9]{32}")))
        val scenario = requireNotNull(args.getString("session_gate_case"))
        val file = File(instrumentation.targetContext.noBackupFilesDir, "session-gate-$run-$scenario")
        val key = AndroidSecretKeyProvider("taxido.test.session-gate.$run.$scenario")
        val disk = EncryptedSessionStore(AndroidAtomicBlob(file), key)
        val api = FixtureApi()

        if (args.getString("session_gate_phase") == "probe") {
            try {
                val auth = AuthRepository(api, disk)
                auth.bootstrap()
                when (scenario) {
                    "before-seal", "isolation" -> {
                        if (scenario == "isolation") {
                            assertEquals(SessionStatus.ANONYMOUS, auth.state.value.status)
                            assertTrue(api.refreshInputs.isEmpty())
                        } else {
                            assertEquals(accountA, auth.state.value.identity)
                            assertEquals(listOf(tokens(if (scenario == "isolation") 1 else 2).refresh), api.refreshInputs)
                        }
                    }
                    "switch-complete" -> {
                        assertEquals(accountB, auth.state.value.identity)
                        assertEquals(listOf(tokens(3).refresh), api.refreshInputs)
                    }
                    else -> {
                        assertNull(auth.state.value.identity)
                        assertTrue(api.refreshInputs.isEmpty())
                        val expected = when (scenario) {
                            "logout-sealed", "switch-sealed" -> SessionStatus.LOGOUT_UNCONFIRMED
                            "rotating" -> SessionStatus.SESSION_EXPIRED
                            else -> SessionStatus.ANONYMOUS
                        }
                        assertEquals(expected, auth.state.value.status)
                    }
                }
                signal("probed:$scenario")
            } finally { disk.clear() }
            return@runBlocking
        }

        val readyStarted = CompletableDeferred<Unit>()
        val releaseReady = CountDownLatch(1)
        val hitReadyRace = scenario in setOf("before-seal", "logout-sealed", "switch-sealed")
        val store = object : SessionStore by disk {
            override fun save(value: StoredRefresh) {
                if (hitReadyRace && value.recovery == Recovery.READY && value.token == tokens(2).refresh) {
                    readyStarted.complete(Unit)
                    check(releaseReady.await(10, TimeUnit.SECONDS))
                    disk.save(value)
                    if (scenario == "before-seal") hold(scenario)
                } else disk.save(value)
            }
            override fun clear() {
                if (scenario == "switch-sealed" && releaseReady.count == 0L) {
                    assertEquals(Recovery.LOGOUT_PENDING, disk.load()?.recovery)
                    hold(scenario)
                }
                disk.clear()
            }
        }
        val auth = AuthRepository(api, store)
        auth.login(accountA.email, "synthetic")
        assertEquals(accountA, auth.state.value.identity)
        assertNull(key.get().encoded)
        val oldEpoch = auth.state.value.epoch
        when (scenario) {
            "rotating" -> {
                api.beforeRefresh = {
                    assertEquals(Recovery.ROTATING, disk.load()?.recovery)
                    hold(scenario)
                }
                auth.request("GET", "/api/v1/drivers/me")
            }
            "before-seal", "logout-sealed", "switch-sealed" -> {
                api.beforeLogout = {
                    assertEquals(tokens(2).refresh, it)
                    assertEquals(Recovery.LOGOUT_PENDING, disk.load()?.recovery)
                    hold(scenario)
                }
                launch {
                    try { auth.request("GET", "/api/v1/drivers/me"); fail("Old request returned") }
                    catch (error: AuthException) { assertEquals(Failure.STALE, error.failure) }
                }
                withTimeout(10_000) { readyStarted.await() }
                launch { if (scenario == "switch-sealed") auth.login(accountB.email, "synthetic") else auth.logout() }
                try {
                    withTimeout(10_000) { auth.state.first { it.epoch != oldEpoch } }
                    assertNull(auth.state.value.identity)
                } finally { releaseReady.countDown() }
            }
            "switch-cleared" -> {
                api.beforeLoginB = { assertNull(disk.load()); hold(scenario) }
                auth.login(accountB.email, "synthetic")
            }
            "switch-complete" -> {
                auth.login(accountB.email, "synthetic")
                assertEquals(accountB, auth.state.value.identity)
                hold(scenario)
            }
            "logout-complete" -> {
                auth.logout()
                assertEquals(LogoutResult.CONFIRMED, auth.state.value.logoutResult)
                assertNull(disk.load())
                hold(scenario)
            }
            "isolation" -> {
                run {
                    auth.forgetLocal()
                    assertEquals(LogoutResult.LOCAL_ONLY, auth.state.value.logoutResult)
                }
                hold(scenario)
            }
            else -> error("Unknown scenario")
        }
        Unit
    }
}
