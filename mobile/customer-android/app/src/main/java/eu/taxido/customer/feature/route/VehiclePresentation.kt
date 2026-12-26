package eu.taxido.customer.feature.route

fun VehicleCategory.displayName() = when (this) {
    VehicleCategory.ECONOMY -> "Economy"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XXL -> "XXL"
}
