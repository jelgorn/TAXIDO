package eu.taxido.mobile

import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.mobile.core.auth.AuthRepository
import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.MobileHttpApi
import eu.taxido.mobile.core.security.androidSessionStore
import eu.taxido.mobile.feature.driver.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.io.File

class DriverRealtimeDeviceTest {
    @Test fun activeV2With101SettledRidesAndPresenceChange() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("rt03") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = File(context.filesDir, "rt03-fixture")
        val (url, email, password) = config.readLines()
        config.delete()
        val api = MobileHttpApi(url, true)
        val auth = AuthRepository(api, androidSessionStore(context))
        auth.login(email, password)
        val session = auth.state.value
        assertEquals("Fixture login failure ${session.failure}", eu.taxido.mobile.core.auth.SessionStatus.AUTHENTICATED, session.status)
        val repo = DriverRepository(auth, requireNotNull(session.identity), session.epoch)
        val clock = object : LocationClock {
            override fun elapsedNanos() = android.os.SystemClock.elapsedRealtimeNanos()
            override fun now() = Instant.now()
        }
        val parent = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val owner = withContext(Dispatchers.Main) {
            DriverSessionCoordinator(repo, clock, parent, realtimeEnabled = true).also { it.service(true) }
        }
        try {
            val ready = withTimeout(20000) { owner.state.first { it.transport == DriverTransport.HEALTHY } }
            assertNotNull(ready.checkpoint)
            assertEquals(1, repo.history(10, 10).items.size)
            assertTrue(repo.history(0, 10).hasMore)
            val online = !requireNotNull(ready.display).profile.online
            auth.request("PATCH", "/api/v1/drivers/me/presence", """{"online":$online}""", expectedEpoch = session.epoch)
            withTimeout(20000) {
                owner.state.first { it.transport == DriverTransport.HEALTHY && it.historyGeneration > ready.historyGeneration &&
                    it.checkpoint?.readiness?.profile?.online == online }
            }
            assertTrue(owner.realtimeCounters.proofs > 0)
            assertEquals(0, owner.realtimeCounters.fallbacks)
        } finally {
            withContext(Dispatchers.Main) { owner.close(); parent.cancel() }
            auth.logout()
        }
        Unit
    }
}
