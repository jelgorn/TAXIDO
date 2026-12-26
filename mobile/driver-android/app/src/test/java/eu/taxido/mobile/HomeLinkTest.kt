package eu.taxido.mobile

import eu.taxido.mobile.core.location.LocationStatus
import eu.taxido.mobile.core.location.ShiftStatus
import eu.taxido.mobile.feature.driver.HomeLink
import eu.taxido.mobile.feature.driver.homeLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeLinkTest {
    private fun link(online: Boolean = true, settingUp: Boolean = false, service: ShiftStatus = ShiftStatus.RUNNING,
        location: LocationStatus = LocationStatus.CONFIRMED, confirmed: Boolean = true, networkLost: Boolean = false) =
        homeLink(online, settingUp, service, location, confirmed, networkLost)

    @Test fun onlyAConfirmedPositionShowsPlainOnline() {
        assertNull(link())
        assertNull(link(location = LocationStatus.UPLOADING))
        assertNull(link(online = false, service = ShiftStatus.STOPPED, confirmed = false))
    }

    @Test fun everyGapIsNamedWhileTheAppRecoversByItself() {
        assertEquals(HomeLink.CONNECTING, link(online = false, settingUp = true, service = ShiftStatus.STOPPED, confirmed = false))
        assertEquals(HomeLink.CONNECTING, link(service = ShiftStatus.STOPPED, confirmed = false))
        assertEquals(HomeLink.CONNECTING, link(location = LocationStatus.SEARCHING, confirmed = false))
        assertEquals(HomeLink.WEAK_GPS, link(location = LocationStatus.STALE, confirmed = false))
        assertEquals(HomeLink.WEAK_GPS, link(location = LocationStatus.INACCURATE, confirmed = false))
        assertEquals(HomeLink.NETWORK, link(service = ShiftStatus.NETWORK))
        assertEquals(HomeLink.NETWORK, link(networkLost = true))
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LinkNoticesTest {
    @Test fun oneConfirmationPerRealOutageAndNoneForAFlappingSignal() = kotlinx.coroutines.test.runTest {
        val notices = eu.taxido.mobile.feature.driver.LinkNotices { testScheduler.currentTime * 1_000_000 }
        // Lost and back within the debounce: nothing to announce.
        kotlinx.coroutines.withTimeoutOrNull(1_000) { notices.observe(HomeLink.NETWORK) }
        assertNull(notices.observe(null))
        assertNull(notices.observe(HomeLink.NETWORK))
        assertEquals("Pripojenie obnovené.", notices.observe(null))
        assertNull(notices.observe(null))
        // A second outage right away stays quiet; a later one is confirmed again.
        assertNull(notices.observe(HomeLink.WEAK_GPS))
        assertNull(notices.observe(null))
        testScheduler.advanceTimeBy(31_000)
        assertNull(notices.observe(HomeLink.WEAK_GPS))
        assertEquals("Poloha obnovená.", notices.observe(null))
    }
}
