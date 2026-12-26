package eu.taxido.mobile

import eu.taxido.mobile.core.location.LocationClock
import eu.taxido.mobile.core.network.AuthException
import eu.taxido.mobile.core.network.Failure
import eu.taxido.mobile.feature.driver.DriverSessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverRt03RestParityTest {
    @Test fun eightIdleSchedulesWithDefaultBuildConfiguration() = runTest {
        data class Profile(val name: String, val foreground: Boolean, val service: Boolean, val online: Boolean,
            val down: Boolean, val readiness: Int, val list: Int, val refresh: Int)
        // Rotation requests a current-generation readiness read even when the offer GET triggered it.
        val profiles = listOf(
            Profile("offline-fg", true, false, false, false, 362, 0, 1),
            Profile("offline-bg", false, false, false, false, 0, 0, 0),
            Profile("online-fg", true, false, true, false, 361, 362, 1),
            Profile("online-bg", false, true, true, false, 361, 362, 1),
            Profile("healthy", true, true, true, false, 361, 362, 1),
            Profile("sse-unavailable", true, false, true, false, 361, 362, 1),
            Profile("network-unavailable", true, false, true, true, 32, 0, 0),
            Profile("return-to-sse", true, true, true, false, 361, 362, 1),
        )
        val clock = object : LocationClock {
            override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            override fun now() = DriverFixtures.time.plusMillis(testScheduler.currentTime)
        }
        val measured = mutableListOf<Profile>()
        for (profile in profiles) {
            val api = DriverFixtures.Api()
            api.responseFor = { request ->
                if (request.path.endsWith("/offers")) """{"items":[],"page":0,"size":20,"hasNext":false}""" else null
            }
            if (!profile.online) api.profile = api.profile.replace("\"online\":true", "\"online\":false")
            var refreshes = 0
            api.onRefresh = { refreshes++ }
            val repo = DriverFixtures.repository(api).first
            val coordinator = DriverSessionCoordinator(repo, clock, backgroundScope)
            coordinator.foreground(Any(), profile.foreground, 0)
            coordinator.service(profile.service)
            val begun = testScheduler.currentTime
            var rejectFirstExpiredAccess = true
            api.onRequest = {
                if (profile.down) throw AuthException(Failure.NETWORK)
                if (rejectFirstExpiredAccess && testScheduler.currentTime - begun >= 900_000) {
                    rejectFirstExpiredAccess = false
                    throw AuthException(Failure.UNAUTHORIZED)
                }
            }
            runCurrent()
            advanceTimeBy(1_800_000)
            val readiness = api.calls.count { it.path.endsWith("/readiness") }
            val offers = api.calls.count { it.path.endsWith("/offers") }
            measured += profile.copy(readiness = readiness, list = offers, refresh = refreshes)
            assertEquals(profile.name, readiness + offers, api.calls.size)
            assertEquals(profile.name, (readiness + offers + 2 + refreshes * 2).toLong(), repo.auth.httpRequests)
            coordinator.close()
            runCurrent()
        }
        assertEquals(profiles, measured)
    }
}
