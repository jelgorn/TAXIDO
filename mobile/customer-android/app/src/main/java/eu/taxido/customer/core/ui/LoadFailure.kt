package eu.taxido.customer.core.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import eu.taxido.customer.core.network.Failure
import eu.taxido.customer.core.ui.design.*

/** A first load that failed. Content that is already on screen stays there with an inline message instead. */
@Composable
fun LoadFailure(title: String, failure: Failure, retry: () -> Unit) {
    val offline = failure == Failure.NETWORK
    TaxidoEmptyState(title, failure.message(), if (offline) TaxidoIcons.Offline else TaxidoIcons.LoadFailed) {
        TaxidoButton("Skúsiť znova", retry, Modifier.fillMaxWidth())
    }
}
