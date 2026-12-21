package eu.taxido.customer.feature.route

fun VehicleCategory.displayName() = when (this) {
    VehicleCategory.ECONOMY -> "Comfort"
    VehicleCategory.BUSINESS -> "Business"
    VehicleCategory.FIRST_CLASS -> "First Class"
    VehicleCategory.XX7 -> "XXL"
}

fun VehicleCategory.description() = when (this) {
    VehicleCategory.ECONOMY -> "Cenovo dostupná jazda"
    VehicleCategory.BUSINESS -> "Viac pohodlia na ceste"
    VehicleCategory.FIRST_CLASS -> "Prémiová kategória"
    VehicleCategory.XX7 -> "Viac priestoru na cestu"
}
