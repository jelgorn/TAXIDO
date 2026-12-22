package eu.taxido.customer.feature.route

fun VehicleCategory.displayName() = when (this) {
    VehicleCategory.ECONOMY -> "Comfort"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XX7 -> "XXL"
}
