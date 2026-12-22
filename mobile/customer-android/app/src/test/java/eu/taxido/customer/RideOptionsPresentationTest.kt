package eu.taxido.customer

import eu.taxido.customer.feature.rideoptions.*
import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class RideOptionsPresentationTest {
    private val nbsp = "\u00A0"
    private fun ready(estimate: RideOptionsEstimate = estimateOf(VehicleCategory.ECONOMY to "8.90", VehicleCategory.BUSINESS to "12.40", VehicleCategory.XX7 to "14.20")) =
        RideOfferModel().routeChanged(1).estimateRequested(1).estimateLoaded(1, snapshotOf(estimate))
    private fun row(ui: VehicleSelectionUi, category: VehicleCategory) = ui.rows.first { it.category == category }

    @Test fun categoryNamesKeepBackendEnumsButUseCustomerNames() {
        assertEquals(listOf("Comfort", "Business", "First Class", "XXL"), VehicleCategory.entries.map { it.rideOptionName() })
        assertEquals("ECONOMY", VehicleCategory.ECONOMY.name); assertEquals("XX7", VehicleCategory.XX7.name)
        VehicleCategory.entries.forEach { assertTrue(it.rideOptionDescription().isNotBlank()) }
    }

    @Test fun descriptionsMakeNoCapacityEtaOrPriceClaims() {
        VehicleCategory.entries.forEach { c ->
            val text = c.rideOptionDescription()
            assertFalse(text, Regex("[0-9]").containsMatchIn(text))
        }
    }

    @Test fun euroFormattingIsSlovakWithNonBreakingSpace() {
        assertEquals("8,90${nbsp}€", formatEuro(BigDecimal("8.9")))
        assertEquals("14,20${nbsp}€", formatEuro(BigDecimal("14.20")))
    }

    @Test fun idleAndLoadingStatesOfferNoPriceAndNoAction() {
        val idle = RideOfferModel().presentation(rideNow)
        assertEquals(VehicleSelectionStage.IDLE, idle.stage); assertTrue(idle.rows.isEmpty()); assertFalse(idle.cta.enabled)
        val loading = RideOfferModel().routeChanged(1).estimateRequested(1).presentation(rideNow)
        assertEquals(VehicleSelectionStage.LOADING, loading.stage); assertTrue(loading.cta.busy); assertFalse(loading.cta.enabled)
        assertNull(loading.priceText)
    }

    @Test fun availableEstimateShowsFourRowsAndIsNeverBinding() {
        val ui = ready().select(VehicleCategory.BUSINESS, rideNow).presentation(rideNow)
        assertEquals(VehicleSelectionStage.READY, ui.stage)
        assertEquals(4, ui.rows.size)
        assertFalse(ui.binding)
        assertEquals("12,40${nbsp}€", ui.priceText); assertEquals("Odhad ceny", ui.priceCaption)
        assertEquals(VehicleAction.REQUEST_OFFER, ui.cta.action)
        assertNotEquals(VehicleAction.CONTINUE, ui.cta.action)
        assertTrue(ui.cta.label.contains("Business"))
        assertTrue(row(ui, VehicleCategory.BUSINESS).selected)
        assertFalse(row(ui, VehicleCategory.ECONOMY).selected)
        assertTrue(ui.message!!.contains("Orientačný odhad"))
    }

    @Test fun noCategorySelectedMeansNoPriceBlockAndDisabledHint() {
        val ui = ready().presentation(rideNow)
        assertNull(ui.priceText); assertFalse(ui.cta.enabled); assertEquals(VehicleAction.NONE, ui.cta.action)
    }

    @Test fun unpricedCategoryIsShownButNotSelectable() {
        val ui = ready().presentation(rideNow)
        val first = row(ui, VehicleCategory.FIRST_CLASS)
        assertNull(first.priceText); assertFalse(first.selectable); assertEquals(RowTone.MUTED, first.tone)
        assertEquals("Pre túto trasu nie je dostupná cena", first.note)
        assertTrue(row(ui, VehicleCategory.ECONOMY).selectable)
    }

    @Test fun everyAvailabilityStateHasHonestRowText() {
        fun note(state: RideAvailability) = row(ready(estimateOf(VehicleCategory.ECONOMY to "5.00", availability = state)).presentation(rideNow), VehicleCategory.ECONOMY)
        assertEquals("Objednávky momentálne nie sú dostupné", note(RideAvailability.SERVICE_NOT_READY).note)
        assertEquals("Nenašiel sa vhodný vodič v okolí", note(RideAvailability.NO_NEARBY_DRIVER).note)
        assertEquals("Dostupnosť vodiča zatiaľ nepoznáme", note(RideAvailability.AVAILABILITY_UNKNOWN).note)
        val candidate = note(RideAvailability.CANDIDATE_DETECTED)
        assertTrue(candidate.note!!.contains("nie je zaručené"))
        assertFalse(candidate.note!!.contains("k dispozícii"))
        // A price exists for all of them, so the category stays selectable; the note is the warning.
        RideAvailability.entries.filter { it != RideAvailability.UNPRICED }.forEach { assertTrue(note(it).selectable) }
    }

    @Test fun noDriversMarkNeedsAFreshAnswerWithoutADriverInEveryCategory() {
        val all = VehicleCategory.entries.map { it to "8.90" }.toTypedArray()
        val none = ready(estimateOf(*all, availability = RideAvailability.NO_NEARBY_DRIVER))
        val ui = none.presentation(rideNow)
        assertTrue(ui.noDrivers); assertEquals(4, ui.rows.count { it.selectable })
        assertFalse(none.presentation(rideNow.plusSeconds(90)).noDrivers) // expired
        assertFalse(ready(estimateOf(*all)).presentation(rideNow).noDrivers) // unknown is not "none"
        assertFalse(ready(estimateOf(VehicleCategory.ECONOMY to "8.90", availability = RideAvailability.NO_NEARBY_DRIVER)).presentation(rideNow).noDrivers)
        for (failure in listOf(RideOptionsFailure.OFFLINE, RideOptionsFailure.SERVER_UNAVAILABLE))
            assertFalse(RideOfferModel().routeChanged(1).estimateRequested(1).estimateFailed(1, failure).presentation(rideNow).noDrivers)
    }

    @Test fun noPricedCategoryOffersRouteEditing() {
        val ui = ready(estimateOf()).presentation(rideNow)
        assertEquals(VehicleSelectionStage.READY, ui.stage)
        assertEquals(VehicleAction.EDIT_ROUTE, ui.cta.action); assertTrue(ui.warning)
        assertTrue(ui.rows.none { it.selectable })
    }

    @Test fun expiredEstimateHidesPricesAndOffersRefreshKeepingTheChoice() {
        val model = ready().select(VehicleCategory.BUSINESS, rideNow)
        val ui = model.presentation(rideNow.plusSeconds(90))
        assertEquals(VehicleSelectionStage.EXPIRED, ui.stage)
        assertTrue(ui.rows.all { it.priceText == null && !it.selectable && !it.selected })
        assertNull(ui.priceText); assertEquals(VehicleAction.REFRESH_PRICE, ui.cta.action); assertFalse(ui.binding)
        assertEquals(VehicleCategory.BUSINESS, model.selected)
    }

    @Test fun refreshingStateIsBusyAndKeepsTheSelectionVisible() {
        val ui = ready().select(VehicleCategory.ECONOMY, rideNow).estimateRequested(1).presentation(rideNow)
        assertEquals(VehicleSelectionStage.REFRESHING, ui.stage); assertTrue(ui.cta.busy); assertFalse(ui.cta.enabled)
        assertTrue(row(ui, VehicleCategory.ECONOMY).selected); assertTrue(ui.rows.none { it.selectable })
    }

    @Test fun refreshingAnAlreadyExpiredEstimateStaysBusyWithoutStalePrices() {
        val ui = ready().estimateRequested(1).presentation(rideNow.plusSeconds(100))
        assertEquals(VehicleSelectionStage.EXPIRED, ui.stage); assertTrue(ui.cta.busy); assertTrue(ui.rows.all { it.priceText == null })
    }

    @Test fun failureStatesHaveDistinctTextsAndActions() {
        val texts = RideOptionsFailure.entries.map { it.text() }
        assertEquals(texts.size, texts.toSet().size)
        fun ui(reason: RideOptionsFailure) = RideOfferModel().routeChanged(1).estimateRequested(1).estimateFailed(1, reason).presentation(rideNow)
        val offline = ui(RideOptionsFailure.OFFLINE)
        assertEquals(VehicleSelectionStage.FAILED, offline.stage); assertEquals(VehicleAction.RETRY, offline.cta.action)
        assertTrue(offline.message!!.contains("pripojenie"))
        assertEquals(VehicleAction.RETRY, ui(RideOptionsFailure.SERVER_UNAVAILABLE).cta.action)
        assertEquals(VehicleAction.RETRY, ui(RideOptionsFailure.TIMEOUT).cta.action)
        assertEquals(VehicleAction.RETRY, ui(RideOptionsFailure.INVALID_RESPONSE).cta.action)
        assertEquals(VehicleAction.EDIT_ROUTE, ui(RideOptionsFailure.ROUTE_NOT_FOUND).cta.action)
        assertEquals(VehicleAction.EDIT_ROUTE, ui(RideOptionsFailure.OUTSIDE_COVERAGE).cta.action)
        assertTrue(RideOptionsFailure.entries.all { ui(it).rows.isEmpty() && ui(it).priceText == null && !ui(it).binding })
    }

    @Test fun requestingOfferIsBusyAndStillMarkedAsEstimate() {
        val ui = ready().select(VehicleCategory.ECONOMY, rideNow).offerRequested(VehicleCategory.ECONOMY, rideNow).presentation(rideNow)
        assertEquals(VehicleSelectionStage.REQUESTING_OFFER, ui.stage); assertTrue(ui.cta.busy); assertFalse(ui.binding)
        assertEquals("Odhad ceny", ui.priceCaption)
    }

    @Test fun changedPriceShowsBothAmountsAndRequiresExplicitConfirmation() {
        val offer = AuthoritativeOffer(UUID.randomUUID(), VehicleCategory.ECONOMY, BigDecimal("9.40"), rideNow.plusSeconds(300))
        val ui = ready().select(VehicleCategory.ECONOMY, rideNow).offerRequested(VehicleCategory.ECONOMY, rideNow)
            .offerLoaded(1, offer, rideNow).presentation(rideNow)
        assertEquals(VehicleSelectionStage.PRICE_CHANGED, ui.stage); assertFalse(ui.binding)
        assertEquals("9,40${nbsp}€", ui.priceText)
        assertTrue(ui.message!!.contains("8,90${nbsp}€") && ui.message!!.contains("9,40${nbsp}€"))
        assertEquals(VehicleAction.CONFIRM_PRICE_CHANGE, ui.cta.action); assertTrue(ui.cta.label.contains("9,40"))
        assertNotNull(ui.priceChange); assertNotNull(ui.validUntil)
    }

    @Test fun onlyAConfirmedValidOfferIsBinding() {
        val offer = AuthoritativeOffer(UUID.randomUUID(), VehicleCategory.ECONOMY, BigDecimal("8.90"), rideNow.plusSeconds(300))
        val ui = ready().select(VehicleCategory.ECONOMY, rideNow).offerRequested(VehicleCategory.ECONOMY, rideNow)
            .offerLoaded(1, offer, rideNow).presentation(rideNow)
        assertEquals(VehicleSelectionStage.OFFER_READY, ui.stage); assertTrue(ui.binding)
        assertEquals("Potvrdená cena", ui.priceCaption); assertEquals(VehicleAction.CONTINUE, ui.cta.action)
        assertEquals(rideNow.plusSeconds(300), ui.validUntil)
        assertTrue("Availability is still not promised", ui.message!!.contains("nie je zaručená"))
        // Every non-offer stage is non-binding and never offers CONTINUE.
        val others = listOf(ready().presentation(rideNow), ready().presentation(rideNow.plusSeconds(500)),
            RideOfferModel().presentation(rideNow))
        others.forEach { assertFalse(it.binding); assertNotEquals(VehicleAction.CONTINUE, it.cta.action) }
    }
}
