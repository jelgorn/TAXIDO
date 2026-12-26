package eu.taxido.mobile

import androidx.lifecycle.viewModelScope
import eu.taxido.mobile.core.location.*
import eu.taxido.mobile.feature.driver.*
import eu.taxido.mobile.feature.offers.DriverCommands
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DriverIdlePollingTest {
    @Test fun offlineForeground() = measure(online = false, foreground = true, service = false)
    @Test fun offlineBackground() = measure(online = false, foreground = false, service = false)
    @Test fun onlineForeground() = measure(online = true, foreground = true, service = false)
    @Test fun onlineBackground() = measure(online = true, foreground = false, service = false)
    @Test fun onlineForegroundWithService() = measure(online = true, foreground = true, service = true)
    @Test fun onlineBackgroundWithService() = measure(online = true, foreground = false, service = true)

    @Test fun recreatingViewModelDoesNotRestartTheSharedLoops() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val (repo, api) = DriverFixtures.repository()
            val clock = object : LocationClock {
                override fun now() = DriverFixtures.time.plusMillis(testScheduler.currentTime)
                override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            }
            val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
            val commands = DriverCommands(DriverFixtures.Store(), dispatcher)
            val shift = DriverShift(repo, source, clock, commands, backgroundScope)
            val old = DriverViewModel(repo, commands, source, clock, shift = shift)
            val latest = DriverViewModel(repo, commands, source, clock, shift = shift)
            try {
                old.foreground(true, true, false)
                runCurrent()
                assertTrue(shift.requestStart(true))
                assertTrue(shift.activate())
                runCurrent()
                advanceTimeBy(2_000)
                latest.foreground(true, true, false)
                old.foreground(false, true, false)
                runCurrent()
                assertTrue(latest.state.value.fresh)
                assertEquals(1, api.calls.count { it.path.endsWith("/readiness") })
                assertEquals(1, api.calls.count { it.path.endsWith("/offers") })
                latest.foreground(false, true, false)
                advanceTimeBy(8_000)
                runCurrent()
                assertEquals(3, api.calls.count { it.path.endsWith("/readiness") })
                assertEquals(3, api.calls.count { it.path.endsWith("/offers") })
                assertEquals(ShiftStatus.RUNNING, shift.state.value.status)
            } finally {
                old.viewModelScope.cancel()
                latest.viewModelScope.cancel()
                shift.close()
            }
        } finally { Dispatchers.resetMain() }
    }

    private fun measure(online: Boolean, foreground: Boolean, service: Boolean) = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val (repo, api) = DriverFixtures.repository()
            if (!online) api.profile = api.profile.replace("\"online\":true", "\"online\":false")
            api.status = "EXPIRED"
            val clock = object : LocationClock {
                override fun now() = DriverFixtures.time.plusMillis(testScheduler.currentTime)
                override fun elapsedNanos() = testScheduler.currentTime * 1_000_000L
            }
            val source = object : ForegroundLocationSource { override fun events() = emptyFlow<LocationEvent>() }
            val commands = DriverCommands(DriverFixtures.Store(), dispatcher)
            val shift = DriverShift(repo, source, clock, commands, backgroundScope)
            val model = DriverViewModel(repo, commands, source, clock, shift = shift)
            try {
                model.foreground(true, true, false)
                runCurrent()
                assertTrue(model.state.value.fresh)
                if (service) {
                    assertTrue(shift.requestStart(true))
                    assertTrue(shift.activate())
                    runCurrent()
                    assertEquals(ShiftStatus.RUNNING, shift.state.value.status)
                }
                if (!foreground) {
                    model.foreground(false, true, false)
                    runCurrent()
                }
                val allCallsAtStart = repo.auth.httpRequests
                api.calls.clear()
                advanceTimeBy(1_800_000)
                runCurrent()
                val gps = api.calls.count { it.method == "PUT" }
                val reads = api.calls.filter { it.method == "GET" }.groupingBy { it.path }.eachCount().toMutableMap()
                val authReads = (repo.auth.httpRequests - allCallsAtStart - api.calls.size).toInt()
                if (authReads > 0) reads["/api/v1/auth/me"] = authReads
                println("RT-00 idle online=" + online + " foreground=" + foreground + " fgs=" + service +
                    " reads=" + reads.toSortedMap() + " total=" + reads.values.sum() + " gps=" + gps)
                assertEquals(0, gps)
                val root = "/api/v1/drivers/me"
                val expected = buildMap {
                    if (foreground || service) put("$root/readiness", 360)
                    if ((foreground || service) && online) put("$root/offers", 360)
                }
                assertEquals(expected, reads)
            } finally {
                model.foreground(false, true, false)
                model.viewModelScope.cancel()
                shift.close()
            }
        } finally { Dispatchers.resetMain() }
    }
}
