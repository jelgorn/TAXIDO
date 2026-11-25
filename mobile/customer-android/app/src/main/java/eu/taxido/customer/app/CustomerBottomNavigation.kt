package eu.taxido.customer.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.*

@Composable
fun CustomerBottomNavigation(destination: CustomerDestination, home: () -> Unit, rides: () -> Unit, account: () -> Unit) {
    NavigationBar(containerColor = LocalTaxidoColors.current.surface, windowInsets = WindowInsets(0, 0, 0, 0)) {
        val sections = listOf(Triple("Domov", R.drawable.ui_home, home), Triple("Moje jazdy", R.drawable.ui_rides, rides),
            Triple("Účet", R.drawable.ui_user, account))
        val selected = when (destination) {
            CustomerDestination.HOME -> 0
            CustomerDestination.ACCOUNT -> 2
            else -> 1
        }
        sections.forEachIndexed { index, (label, icon, action) ->
            NavigationBarItem(selected = selected == index, onClick = action,
                icon = { TaxidoGlyph(icon) }, label = { Text(label) },
                colors = NavigationBarItemDefaults.colors(indicatorColor = LocalTaxidoColors.current.selected,
                    selectedIconColor = LocalTaxidoColors.current.primary, selectedTextColor = LocalTaxidoColors.current.primary,
                    unselectedIconColor = LocalTaxidoColors.current.mutedForeground, unselectedTextColor = LocalTaxidoColors.current.mutedForeground))
        }
    }
}
