package eu.taxido.customer

import eu.taxido.customer.core.network.RideAction
import eu.taxido.customer.feature.booking.BookingRecovery
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.feature.booking.*
import eu.taxido.customer.feature.route.Coordinates
import eu.taxido.customer.feature.route.VehicleCategory
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ActiveRidePresentationTest {
    private val id = UUID.fromString("63e4567e-e89b-12d3-a456-426614174111")
    private val now = Instant.parse("2026-10-29T12:00:00Z")
    private fun point(lat: String, lng: String) = Coordinates.parse(lat, lng)
    private val driver = BookingDriver(UUID.randomUUID(), "Testovací Vodič", true, "4.50".toBigDecimal(), 12)
    private val vehicle = BookingVehicle(UUID.randomUUID(), "Škoda", "Octavia", "Strieborná", "BA123XY", VehicleCategory.BUSINESS)

    private fun detail(status: BookingStatus, via: Boolean = false): BookingView {
        val stops = buildList {
            add(BookingStop(0, "PICKUP", point("48.1", "17.1"), "Hlavná stanica", "Predstaničné nám., Bratislava"))
            if (via) add(BookingStop(1, "VIA", point("48.15", "17.15"), "Historická zastávka", null))
            add(BookingStop(size, "DROPOFF", point("48.2", "17.2"), null, "Letisko M. R. Štefánika"))
        }
        val assigned = status.assigned()
        return BookingView(id, UUID.randomUUID(), UUID.randomUUID(), status, now,
            BookingContact("Zákazník", "+421900000025"),
            BookingPrice(UUID.randomUUID(), VehicleCategory.BUSINESS, "10.00".toBigDecimal(), "2.30".toBigDecimal(), "12.30".toBigDecimal()),
            stops, arrivedAt = if (status in setOf(BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS)) now.plusSeconds(60) else null,
            startedAt = if (status == BookingStatus.IN_PROGRESS) now.plusSeconds(120) else null,
            driver = driver.takeIf { assigned }, vehicle = vehicle.takeIf { assigned })
    }
    private fun ride(status: BookingStatus, fresh: Boolean = true) = RideState(epoch = 1, id = id, detail = detail(status), fresh = fresh)
    private val location = DriverLocationSnapshot(48.12, 17.12, 8.0, now.plusSeconds(170), now.plusSeconds(200))
    private fun reading(status: TrackingStatus, point: DriverLocationSnapshot? = location) = TrackingReading(status, point, id, 1)
    private fun ActiveRidePanelModel.allText() = listOfNotNull(title, supporting, location?.text, vehicle?.title, vehicle?.details,
        vehicle?.registration, driver?.name, driver?.rating, route?.pickup, route?.pickupDetail, route?.dropoff, route?.dropoffDetail) +
        notices.map { it.text }

    @Test fun everyActiveServerStatusMapsToItsPhaseWithServerStatusWording() {
        val phases = mapOf(BookingStatus.SEARCHING to ActiveRidePhase.SEARCHING, BookingStatus.EXPIRED to ActiveRidePhase.NO_DRIVER_FOUND,
            BookingStatus.ASSIGNED to ActiveRidePhase.ASSIGNED, BookingStatus.ARRIVED to ActiveRidePhase.ARRIVED,
            BookingStatus.IN_PROGRESS to ActiveRidePhase.IN_PROGRESS, BookingStatus.UNKNOWN to ActiveRidePhase.VERIFYING)
        for ((status, phase) in phases) {
            val model = requireNotNull(activeRidePanelModel(ride(status)))
            assertEquals(status.name, phase, model.phase)
            assertEquals(status.name, if (status == BookingStatus.EXPIRED) "Momentálne nie sú dostupní vodiči" else status.label(), model.title)
        }
        for (terminal in listOf(BookingStatus.COMPLETED, BookingStatus.CANCELLED, BookingStatus.ABORTED, BookingStatus.WAITING_PAYMENT))
            assertNull(terminal.name, activeRidePanelModel(RideState(id = id, detail = detail(BookingStatus.SEARCHING).copy(status = terminal), fresh = true)))
    }

    @Test fun missingDetailIsVerifyingWithSkeletonOnlyWhileLoadingAndNoInventedData() {
        val loading = requireNotNull(activeRidePanelModel(RideState(id = id, loading = true)))
        assertEquals(ActiveRidePhase.VERIFYING, loading.phase)
        assertEquals("Overujeme stav jazdy…", loading.title)
        assertTrue(loading.showLoadingSkeleton)
        assertNull(loading.vehicle); assertNull(loading.driver); assertNull(loading.location); assertNull(loading.route)
        assertFalse(loading.cancelOffered); assertFalse(loading.refreshEnabled)
        assertFalse(requireNotNull(activeRidePanelModel(RideState(id = id))).showLoadingSkeleton)
    }

    @Test fun cancelIsOfferedUntilTheRideStartsAndEnabledOnlyForAFreshIdleRide() {
        val open = setOf(BookingStatus.SEARCHING, BookingStatus.ASSIGNED, BookingStatus.ARRIVED)
        for (status in BookingStatus.entries.filter { it.active() || it == BookingStatus.EXPIRED }) {
            val model = requireNotNull(activeRidePanelModel(ride(status)))
            assertEquals(status.name, status in open, model.cancelOffered)
            assertEquals(status.name, status in open, model.cancelEnabled)
        }
        assertFalse(activeRidePanelModel(ride(BookingStatus.SEARCHING, fresh = false))!!.cancelEnabled)
        assertTrue(activeRidePanelModel(ride(BookingStatus.SEARCHING, fresh = false))!!.cancelOffered)
        assertFalse(activeRidePanelModel(ride(BookingStatus.SEARCHING).copy(loading = true))!!.cancelEnabled)
        val cancelling = activeRidePanelModel(ride(BookingStatus.SEARCHING).copy(cancelling = true, fresh = false))!!
        assertFalse(cancelling.cancelEnabled); assertFalse(cancelling.refreshEnabled)
        assertEquals(listOf(ActiveRideNoticeKind.CANCELLING), cancelling.notices.map { it.kind })
    }

    @Test fun aRideNeedingADecisionOrCutShortOffersItsSelfServiceSteps() {
        val waiting = ride(BookingStatus.SEARCHING).let { it.copy(detail = it.detail!!.copy(
            recovery = BookingRecovery(replacementPending = true, releaseReason = "VEHICLE_BREAKDOWN"))) }
        val pending = activeRidePanelModel(waiting)!!
        assertEquals("Vodič nie je k dispozícii", pending.title)
        assertEquals(listOf(RideAction.REPLACEMENT), pending.actions)
        assertTrue(pending.cancelEnabled)
        assertEquals(listOf(RideAction.END_REQUEST, RideAction.PROBLEM), activeRidePanelModel(ride(BookingStatus.IN_PROGRESS))!!.actions)
        assertEquals(emptyList<RideAction>(), activeRidePanelModel(ride(BookingStatus.ASSIGNED))!!.actions)
    }

    @Test fun assignedRideShowsVerifiedVehiclePlateAndDriverButNoEtaOrInventedPhoto() {
        val model = activeRidePanelModel(ride(BookingStatus.ASSIGNED), reading(TrackingStatus.WAITING))!!
        assertEquals("BA123XY", model.vehicle!!.registration)
        assertEquals("Škoda Octavia", model.vehicle!!.title)
        assertEquals("Strieborná · Business", model.vehicle!!.details)
        assertFalse(model.vehicleUnverified)
        assertEquals("Testovací Vodič", model.driver!!.name)
        assertEquals("4,50 z 5 · Hodnotení 12", model.driver!!.rating)
        // The server says a photo exists, but none was loaded: the panel must not claim one.
        assertFalse(model.driver!!.photoVerified)
        val eta = Regex("(?i)\\b(eta|min|minút|minúty|príchod o|dorazí o|o \\d+)\\b")
        for (status in listOf(BookingStatus.SEARCHING, BookingStatus.ASSIGNED, BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS))
            for (tracking in TrackingStatus.entries)
                activeRidePanelModel(ride(status), reading(tracking))!!.allText().forEach {
                    assertFalse("$status/$tracking: $it", eta.containsMatchIn(it))
                }
    }

    @Test fun driverWithoutRatingsOrNameIsNotGivenFakeValues() {
        val anonymous = detail(BookingStatus.ASSIGNED).copy(driver = driver.copy(name = null, average = null, count = 0, hasPhoto = false))
        val model = activeRidePanelModel(RideState(id = id, detail = anonymous, fresh = true))!!
        assertEquals("Meno vodiča nie je dostupné", model.driver!!.name)
        assertEquals("Zatiaľ bez hodnotení", model.driver!!.rating)
    }

    @Test fun assignmentFallbackHasNoColourAndMissingVehicleIsReportedAsUnverified() {
        val noVehicle = detail(BookingStatus.ASSIGNED).copy(vehicle = null)
        val assignment = BookingAssignment(id, BookingStatus.ASSIGNED, driver.id, UUID.randomUUID(), "KE999AA", "Toyota", "Corolla", VehicleCategory.ECONOMY)
        val fallback = activeRidePanelModel(RideState(id = id, detail = noVehicle, assignment = assignment, fresh = true))!!
        assertEquals("KE999AA", fallback.vehicle!!.registration)
        assertEquals("Economy", fallback.vehicle!!.details)
        // An assignment for another booking is never presented.
        val foreign = activeRidePanelModel(RideState(id = id, detail = noVehicle, assignment = assignment.copy(bookingId = UUID.randomUUID()), fresh = true))!!
        assertNull(foreign.vehicle); assertTrue(foreign.vehicleUnverified)
        assertNull("Vehicle shows only after assignment", activeRidePanelModel(ride(BookingStatus.SEARCHING))!!.vehicle)
        assertFalse(activeRidePanelModel(ride(BookingStatus.SEARCHING))!!.vehicleUnverified)
    }

    @Test fun confirmedAndStaleLocationAreNeverDescribedAsCurrentOrLive() {
        val confirmed = activeRidePanelModel(ride(BookingStatus.ASSIGNED), reading(TrackingStatus.CONFIRMED))!!
        assertEquals(DriverLocationNotice.LAST_CONFIRMED, confirmed.location!!.notice)
        assertTrue(confirmed.location!!.text.startsWith("Posledná potvrdená poloha vodiča"))
        assertEquals(location.observedAt, confirmed.location!!.observedAt)
        assertSame(location, confirmed.mapDriverPoint); assertFalse(confirmed.mapDriverPointOld)
        val stale = activeRidePanelModel(ride(BookingStatus.IN_PROGRESS), reading(TrackingStatus.STALE))!!
        assertEquals(DriverLocationNotice.LAST_CONFIRMED_OLD, stale.location!!.notice)
        assertTrue(stale.location!!.text.startsWith("Posledná potvrdená poloha vodiča je staršia"))
        assertTrue(stale.mapDriverPointOld)
        val live = Regex("(?i)aktuáln|živ|práve teraz|v reálnom čase|live")
        for (status in listOf(BookingStatus.ASSIGNED, BookingStatus.ARRIVED, BookingStatus.IN_PROGRESS))
            for (tracking in TrackingStatus.entries) for (map in listOf(true, false)) {
                val text = activeRidePanelModel(ride(status), reading(tracking), mapAvailable = map)!!.location!!.text
                assertFalse("$status/$tracking/$map: $text", live.containsMatchIn(text))
            }
    }

    @Test fun pointIsDroppedWhenRideIsNotFreshOrNotAssignedAndStatusFallsBackToUnavailable() {
        val unverified = activeRidePanelModel(ride(BookingStatus.ASSIGNED, fresh = false), reading(TrackingStatus.CONFIRMED))!!
        assertNull(unverified.mapDriverPoint)
        assertEquals(DriverLocationNotice.UNAVAILABLE, unverified.location!!.notice)
        assertNull(unverified.location!!.observedAt)
        val missingPoint = activeRidePanelModel(ride(BookingStatus.ASSIGNED), reading(TrackingStatus.STALE, point = null))!!
        assertEquals(DriverLocationNotice.UNAVAILABLE, missingPoint.location!!.notice)
        val searching = activeRidePanelModel(ride(BookingStatus.SEARCHING), reading(TrackingStatus.CONFIRMED))!!
        assertNull(searching.location); assertNull(searching.mapDriverPoint)
        assertNull(activeRidePanelModel(ride(BookingStatus.EXPIRED), reading(TrackingStatus.CONFIRMED))!!.location)
    }

    @Test fun everyTrackingStatusHasItsOwnHonestWording() {
        val notices = mapOf(TrackingStatus.WAITING to DriverLocationNotice.WAITING, TrackingStatus.EXPIRED to DriverLocationNotice.EXPIRED,
            TrackingStatus.UNAVAILABLE to DriverLocationNotice.UNAVAILABLE, TrackingStatus.NETWORK to DriverLocationNotice.NETWORK)
        for ((tracking, notice) in notices) {
            for (sample in listOf(null, location)) {
                val model = activeRidePanelModel(ride(BookingStatus.ARRIVED), reading(tracking, point = sample))!!
                assertEquals(notice, model.location!!.notice)
                assertNull("$tracking never draws a point", model.mapDriverPoint)
                assertNull(model.location!!.observedAt)
            }
        }
        assertEquals("Platnosť poslednej potvrdenej polohy vodiča vypršala.",
            activeRidePanelModel(ride(BookingStatus.ARRIVED), reading(TrackingStatus.EXPIRED, null))!!.location!!.text)
        val noMap = activeRidePanelModel(ride(BookingStatus.ARRIVED), reading(TrackingStatus.CONFIRMED), mapAvailable = false)!!
        assertTrue(noMap.location!!.text.contains("mapa ju však teraz nemôže zobraziť"))
        assertTrue(noMap.notices.any { it.kind == ActiveRideNoticeKind.MAP_UNAVAILABLE })
    }

    @Test fun routeIsAToBOnlyEvenWhenAHistoricViaStopIsPresent() {
        val model = activeRidePanelModel(RideState(id = id, detail = detail(BookingStatus.ASSIGNED, via = true), fresh = true))!!
        val route = model.route!!
        assertEquals("Hlavná stanica", route.pickup)
        assertEquals("Predstaničné nám., Bratislava", route.pickupDetail)
        assertEquals("Letisko M. R. Štefánika", route.dropoff)
        assertNull(route.dropoffDetail)
        assertFalse(model.allText().any { it.contains("Historická zastávka") || it.contains("Zastávka") })
        val unnamed = detail(BookingStatus.SEARCHING).copy(stops = listOf(BookingStop(0, "PICKUP", null), BookingStop(1, "DROPOFF", null)))
        val fallback = activeRidePanelModel(RideState(id = id, detail = unnamed, fresh = true))!!.route!!
        assertEquals("Miesto nástupu", fallback.pickup); assertEquals("Cieľ jazdy", fallback.dropoff)
    }

    @Test fun overlaysCoverOfflineServerFailureRefreshUnverifiedMapAndRecovery() {
        fun kinds(state: RideState, map: Boolean = true, restored: Boolean = false) =
            activeRidePanelModel(state, mapAvailable = map, restoredAfterRecovery = restored)!!.notices.map { it.kind }
        val base = ride(BookingStatus.ASSIGNED)
        assertEquals(emptyList<ActiveRideNoticeKind>(), kinds(base))
        assertEquals(listOf(ActiveRideNoticeKind.OFFLINE, ActiveRideNoticeKind.NOT_VERIFIED), kinds(base.copy(failure = Failure.NETWORK, fresh = false)))
        assertEquals(listOf(ActiveRideNoticeKind.SERVER_UNAVAILABLE, ActiveRideNoticeKind.NOT_VERIFIED), kinds(base.copy(failure = Failure.UNAVAILABLE, fresh = false)))
        assertEquals(listOf(ActiveRideNoticeKind.FAILURE, ActiveRideNoticeKind.NOT_VERIFIED), kinds(base.copy(failure = Failure.PROTOCOL, fresh = false)))
        assertEquals(listOf(ActiveRideNoticeKind.REFRESHING), kinds(base.copy(loading = true, fresh = false)))
        assertEquals(listOf(ActiveRideNoticeKind.CANCEL_UNKNOWN, ActiveRideNoticeKind.NOT_VERIFIED), kinds(base.copy(cancelUnknown = true, fresh = false)))
        assertEquals(listOf(ActiveRideNoticeKind.MAP_UNAVAILABLE), kinds(base, map = false))
        assertEquals(listOf(ActiveRideNoticeKind.RESTORED), kinds(base, restored = true))
        assertEquals(ActiveRideTone.SUCCESS, activeRidePanelModel(base, restoredAfterRecovery = true)!!.notices.single().tone)
        assertEquals(ActiveRideTone.INFO, activeRidePanelModel(base.copy(fresh = false), restoredAfterRecovery = true)!!.notices.last().tone)
        // Without server detail there is nothing restored, refreshed or mapped yet.
        assertEquals(emptyList<ActiveRideNoticeKind>(), kinds(RideState(id = id, loading = true), map = false, restored = true))
    }

    @Test fun refreshIsBlockedDuringReadsAndCancellation() {
        val refreshing = activeRidePanelModel(ride(BookingStatus.SEARCHING).copy(loading = true))!!
        assertTrue(refreshing.refreshing); assertFalse(refreshing.refreshEnabled)
        assertTrue(activeRidePanelModel(ride(BookingStatus.SEARCHING, fresh = false))!!.refreshEnabled)
    }

    @Test fun modelsRedactPersonalData() {
        val model = activeRidePanelModel(ride(BookingStatus.ASSIGNED), reading(TrackingStatus.CONFIRMED))!!
        listOf(model.toString(), model.vehicle.toString(), model.driver.toString(), model.route.toString(), model.location.toString()).forEach {
            assertFalse(it, it.contains("BA123XY") || it.contains("Vodič") || it.contains("stanica") || it.contains("48.12"))
        }
    }

    @Test fun `camera leads to the pickup until boarding and then to the destination`() {
        val pickup = eu.taxido.customer.feature.route.Coordinates.from(48.1, 17.1)!!
        val destination = eu.taxido.customer.feature.route.Coordinates.from(48.4, 17.4)!!
        val stops = listOf(eu.taxido.customer.feature.booking.BookingStop(0, "PICKUP", pickup),
            eu.taxido.customer.feature.booking.BookingStop(1, "DROPOFF", destination))
        fun focus(status: eu.taxido.customer.feature.booking.BookingStatus) = eu.taxido.customer.feature.booking.rideFocus(status, stops)
        assertEquals(pickup, focus(eu.taxido.customer.feature.booking.BookingStatus.ASSIGNED))
        assertEquals(pickup, focus(eu.taxido.customer.feature.booking.BookingStatus.ARRIVED))
        assertEquals(destination, focus(eu.taxido.customer.feature.booking.BookingStatus.IN_PROGRESS))
        assertEquals(null, focus(eu.taxido.customer.feature.booking.BookingStatus.SEARCHING))
    }
}
