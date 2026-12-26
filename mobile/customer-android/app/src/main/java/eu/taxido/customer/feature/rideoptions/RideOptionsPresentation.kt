package eu.taxido.customer.feature.rideoptions

import eu.taxido.customer.feature.route.VehicleCategory
import java.math.BigDecimal
import java.time.Instant

/* Pure presentation mapping (no Compose, no resources) so every state is JVM-testable. */

/** Customer-facing names of the four backend categories. */
fun VehicleCategory.rideOptionName(): String = when (this) {
    VehicleCategory.ECONOMY -> "Economy"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XXL -> "XXL"
}

/** Descriptive text only (same wording as the approved web picker); no capacity, model or ETA claims. */
fun VehicleCategory.rideOptionDescription(): String = when (this) {
    VehicleCategory.ECONOMY -> "Pohodlná jazda na každý deň"
    VehicleCategory.BUSINESS -> "Keď chcete cestovať vo vyššej triede"
    VehicleCategory.FIRST_CLASS -> "Najvyššia trieda vozidla"
    VehicleCategory.XXL -> "Spolu aj s väčšou batožinou"
}

/** The only way money is shown: "12,50 €" with a non-breaking space; amounts have at most two decimals by contract. */
fun formatEuro(amount: BigDecimal): String = amount.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString().replace('.', ',') + "\u00A0€"

/** A number that is not money, with the Slovak decimal comma and no trailing zeros. */
fun formatDecimal(value: BigDecimal): String = value.stripTrailingZeros().toPlainString().replace('.', ',')

enum class VehicleSelectionStage {
    IDLE, LOADING, READY, REFRESHING, FAILED, REQUESTING_OFFER, PRICE_CHANGED, OFFER_READY, OFFER_FAILED
}

enum class VehicleAction { NONE, RETRY, EDIT_ROUTE, REQUEST_OFFER, CONFIRM_PRICE_CHANGE, CONTINUE }

enum class RowTone { NORMAL, WARNING, MUTED }

class VehicleRowUi(val category: VehicleCategory, val name: String, val description: String,
    /** Estimate price, or null when unpriced. Never a binding price. */
    val priceText: String?, val note: String?, val tone: RowTone,
    val selectable: Boolean, val selected: Boolean) {
    override fun toString() = "VehicleRowUi[redacted]"
}

class VehicleCtaUi(val action: VehicleAction, val label: String, val enabled: Boolean, val busy: Boolean = false)

class VehicleSelectionUi(
    val stage: VehicleSelectionStage,
    val rows: List<VehicleRowUi>,
    /** Short heading of the price block: "Odhad ceny" for estimates, "Potvrdená cena" only for a real offer. */
    val priceCaption: String?,
    /** Prominent price of the selected category (estimate unless [binding]). */
    val priceText: String?,
    val message: String?,
    val warning: Boolean,
    val cta: VehicleCtaUi,
    val priceChange: PriceChange?,
    /** True only for OFFER_READY: a valid authoritative quote the user may check out with. */
    val binding: Boolean,
    val failure: RideOptionsFailure?,
    /** The server answered and found no nearby driver for any category; never set for a failed, stale or partial answer. */
    val noDrivers: Boolean = false,
) {
    override fun toString() = "VehicleSelectionUi[redacted]"
}

fun RideAvailability.rowNote(): String? = when (this) {
    RideAvailability.UNPRICED -> "Pre túto trasu nie je dostupná cena"
    RideAvailability.SERVICE_NOT_READY -> "Objednávky momentálne nie sú dostupné"
    RideAvailability.NO_NEARBY_DRIVER -> "Nenašiel sa vhodný vodič v okolí"
    RideAvailability.AVAILABILITY_UNKNOWN -> "Dostupnosť vodiča zatiaľ nepoznáme"
    // Reserved by the server contract. A detected candidate is never a promise of a driver.
    RideAvailability.CANDIDATE_DETECTED -> "V okolí môže byť vodič, prijatie jazdy nie je zaručené"
}

fun RideOptionsFailure.text(): String = when (this) {
    RideOptionsFailure.OFFLINE -> "Spojenie sa prerušilo. Skontrolujte pripojenie a načítajte ceny znova. Trasa zostáva zachovaná."
    RideOptionsFailure.TIMEOUT -> "Ceny sa nepodarilo načítať včas. Skúste to znova."
    RideOptionsFailure.SERVER_UNAVAILABLE -> "Cenová služba momentálne nie je dostupná. Skúste to znova neskôr."
    RideOptionsFailure.ESTIMATES_DISABLED -> "Prehľad cien teraz nie je dostupný."
    RideOptionsFailure.RATE_LIMITED -> "Príliš veľa pokusov. Počkajte chvíľu a skúste to znova."
    RideOptionsFailure.ROUTE_NOT_FOUND -> "Nenašla sa overená cestná trasa. Skontrolujte miesto nástupu a cieľ."
    RideOptionsFailure.POINT_SOURCE_UNSUPPORTED -> "Miesto z vyhľadávania tu zatiaľ nie je dostupné. Vymažte ho krížikom a vyberte bod priamo na mape alebo použite polohu zariadenia."
    RideOptionsFailure.REJECTED -> "Ceny pre túto trasu sa nepodarilo vypočítať. Skontrolujte miesta a skúste to znova."
    RideOptionsFailure.INVALID_RESPONSE -> "Ceny sa nepodarilo overiť. Skúste to znova."
}

private const val ESTIMATE_NOTICE = "Orientačný odhad ceny. Záväznú potvrdíme po výbere."

internal fun buildVehicleSelectionUi(model: RideOfferModel, now: Instant): VehicleSelectionUi {
    val snapshot = model.snapshot
    val none = VehicleCtaUi(VehicleAction.NONE, "Vyberte kategóriu vozidla", enabled = false)
    fun ui(stage: VehicleSelectionStage, rows: List<VehicleRowUi> = emptyList(), caption: String? = null, price: String? = null,
        message: String? = null, warning: Boolean = false, cta: VehicleCtaUi = none, change: PriceChange? = null,
        binding: Boolean = false, failure: RideOptionsFailure? = null, noDrivers: Boolean = false) =
        VehicleSelectionUi(stage, rows, caption, price, message, warning, cta, change, binding, failure, noDrivers)

    fun rows(selectable: Boolean): List<VehicleRowUi> = snapshot!!.estimate.options.map { option ->
        val priced = option.priced
        val chosen = priced && option.category == model.selected
        VehicleRowUi(option.category, option.category.rideOptionName(), option.category.rideOptionDescription(),
            priceText = option.grossTotal?.let(::formatEuro),
            note = when {
                !priced -> option.availability.rowNote()
                option.availability == RideAvailability.NO_NEARBY_DRIVER || option.availability == RideAvailability.SERVICE_NOT_READY ||
                    option.availability == RideAvailability.AVAILABILITY_UNKNOWN || option.availability == RideAvailability.CANDIDATE_DETECTED ->
                    option.availability.rowNote()
                else -> null
            },
            tone = when {
                !priced -> RowTone.MUTED
                option.availability == RideAvailability.UNPRICED -> RowTone.MUTED
                else -> if (option.availability == RideAvailability.CANDIDATE_DETECTED) RowTone.NORMAL else RowTone.WARNING
            },
            selectable = selectable && priced, selected = chosen)
    }

    // A held offer outranks the estimate. Once the server stops honouring it, the estimate and its action return.
    val offer = model.offer
    if (offer != null && offer.category == model.selected && snapshot != null && !offer.expired(now)) {
        val change = model.priceChange
        if (change != null) {
            val direction = if (change.increased) "vzrástla" else "klesla"
            return ui(VehicleSelectionStage.PRICE_CHANGED, rows(selectable = false), caption = "Nová cena",
                price = formatEuro(change.authoritative), warning = true, change = change,
                message = "Cena $direction z ${formatEuro(change.estimated)} na ${formatEuro(change.authoritative)}. Pred pokračovaním ju potvrďte.",
                cta = VehicleCtaUi(VehicleAction.CONFIRM_PRICE_CHANGE, "Potvrdiť cenu ${formatEuro(change.authoritative)}", enabled = true))
        }
        return ui(VehicleSelectionStage.OFFER_READY, rows(selectable = false), caption = "Potvrdená cena",
            price = formatEuro(offer.grossTotal), binding = true,
            message = "Cena je záväzná. Dostupnosť vodiča nie je zaručená.",
            cta = VehicleCtaUi(VehicleAction.CONTINUE, "Pokračovať", enabled = true))
    }
    if (model.offerPhase == OfferPhase.REQUESTING && snapshot != null) {
        return ui(VehicleSelectionStage.REQUESTING_OFFER, rows(selectable = false), caption = "Odhad ceny",
            price = model.selected?.let { snapshot.estimate.option(it).grossTotal }?.let(::formatEuro),
            message = "Overujeme záväznú cenu…",
            cta = VehicleCtaUi(VehicleAction.NONE, "Overujeme cenu…", enabled = false, busy = true))
    }
    if (model.offerPhase == OfferPhase.FAILED && snapshot != null) {
        return ui(VehicleSelectionStage.OFFER_FAILED, rows(selectable = true), caption = "Odhad ceny",
            message = model.offerFailure ?: "Záväznú cenu sa nepodarilo získať.", warning = true,
            price = model.selected?.let { snapshot.estimate.option(it).grossTotal }?.let(::formatEuro),
            cta = if (model.selected == null) none else VehicleCtaUi(VehicleAction.REQUEST_OFFER, "Skúsiť znova", enabled = true))
    }

    if (model.estimatePhase == EstimatePhase.FAILED) {
        val reason = model.failure ?: RideOptionsFailure.SERVER_UNAVAILABLE
        return ui(VehicleSelectionStage.FAILED, message = reason.text(), warning = true, failure = reason,
            cta = if (reason.needsRouteEdit) VehicleCtaUi(VehicleAction.EDIT_ROUTE, "Upraviť trasu", enabled = true)
                else VehicleCtaUi(VehicleAction.RETRY, "Skúsiť znova", enabled = true))
    }
    if (snapshot == null) {
        return if (model.estimatePhase == EstimatePhase.LOADING) ui(VehicleSelectionStage.LOADING,
            cta = VehicleCtaUi(VehicleAction.NONE, "Načítavame ceny…", enabled = false, busy = true))
        else ui(VehicleSelectionStage.IDLE, cta = VehicleCtaUi(VehicleAction.NONE, "Najprv potvrďte trasu", enabled = false))
    }
    val selected = model.selected?.takeIf { snapshot.estimate.option(it).priced }
    val selectedPrice = selected?.let { snapshot.estimate.option(it).grossTotal }?.let(::formatEuro)
    if (model.refreshing) {
        return ui(VehicleSelectionStage.REFRESHING, rows(selectable = false), caption = "Odhad ceny", price = selectedPrice,
            cta = VehicleCtaUi(VehicleAction.NONE, "Obnovujeme ceny…", enabled = false, busy = true))
    }
    val anyPriced = snapshot.estimate.options.any { it.priced }
    return ui(VehicleSelectionStage.READY, rows(selectable = true), caption = if (selected != null) "Odhad ceny" else null,
        price = selectedPrice,
        message = if (anyPriced) ESTIMATE_NOTICE else "Pre túto trasu nie je dostupná žiadna kategória vozidla.",
        warning = !anyPriced,
        noDrivers = snapshot.estimate.options.isNotEmpty() && snapshot.estimate.options.all { it.availability == RideAvailability.NO_NEARBY_DRIVER },
        cta = when {
            !anyPriced -> VehicleCtaUi(VehicleAction.EDIT_ROUTE, "Upraviť trasu", enabled = true)
            selected == null -> none
            else -> VehicleCtaUi(VehicleAction.REQUEST_OFFER, "Vybrať ${selected.rideOptionName()}", enabled = true)
        })
}
