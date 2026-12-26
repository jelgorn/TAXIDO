package eu.taxido.mobile.feature.offers

import eu.taxido.mobile.feature.driver.*

fun DriverState.canDecideOffer(): Boolean = active == null && fresh && !busy && pending == null &&
    selectedId != null && detail?.offerId == selectedId && detail.actionable

fun offerCategory(category: VehicleCategory): String = when (category) {
    VehicleCategory.ECONOMY -> "Economy"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XXL -> "XXL"
}
