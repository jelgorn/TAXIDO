package eu.taxido.customer.feature.booking

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.*
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal const val ACTIVE_RIDE_PANEL_TAG = "active-ride-panel"

/**
 * One adaptive bottom panel for every active-ride phase and overlay (Customer UI-04..UI-06).
 *
 * Presentation only: it renders [model] and reports intents through callbacks; it owns no ride
 * state, network, tracking or GPS. [onCancel] must open the host's existing
 * CancelConfirmationDialog, never cancel directly.
 *
 * Scrolling: the panel scrolls its own content with verticalScroll. The host must bound its
 * height (for example Modifier.heightIn(max = …) or a weighted slot over the map) and must not
 * place it inside another vertical scroll container.
 */
@Composable
internal fun ActiveRidePanel(model: ActiveRidePanelModel, onCancel: () -> Unit, onRefresh: () -> Unit,
    modifier: Modifier = Modifier, onSupport: (() -> Unit)? = null, onRetry: (() -> Unit)? = null,
    driverPhoto: Bitmap? = null, zone: ZoneId = ZoneId.systemDefault()) {
    val c = LocalTaxidoColors.current
    val radius = TaxidoDimensions.sheetRadius
    Surface(modifier.fillMaxWidth().testTag(ACTIVE_RIDE_PANEL_TAG), color = c.surface, contentColor = c.foreground,
        shape = RoundedCornerShape(topStart = radius, topEnd = radius), shadowElevation = TaxidoDimensions.sheetElevation) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = TaxidoSpacing.gutter, vertical = TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            // The server ended the search: the ride is over, so this is an empty state with one way forward.
            if (model.phase == ActiveRidePhase.NO_DRIVER_FOUND) TaxidoEmptyState(model.title, model.supporting,
                illustration = R.drawable.illustration_no_drivers, illustrationSize = 160.dp,
                action = onRetry?.let { { TaxidoButton("Skúsiť znova", it, Modifier.fillMaxWidth()) } })
            else Row(horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md), verticalAlignment = Alignment.Top) {
                TaxidoGlyph(TaxidoIcons.Car, Modifier.padding(top = 3.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs)) {
                    Text(model.title, style = TaxidoType.stepHeading,
                        modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                    model.supporting?.let { Text(it, style = TaxidoType.body, color = c.mutedForeground) }
                }
            }
            if (model.showLoadingSkeleton) ActiveRideSkeleton()
            model.notices.forEach { TaxidoFormFeedback(it.text, it.tone.feedback()) }
            model.vehicle?.let { ActiveRideVehicleBlock(it) }
            if (model.vehicleUnverified) Text("Údaje o pridelenom vozidle sa momentálne nedajú overiť.", style = TaxidoType.body)
            model.driver?.let { driver -> ActiveRideDriverRow(driver, driverPhoto.takeIf { driver.photoVerified }) }
            model.location?.let { ActiveRideLocationRow(it, zone) }
            model.route?.let { route ->
                Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                    Text("Trasa", style = TaxidoType.button, modifier = Modifier.semantics { heading() })
                    TaxidoRouteStops(listOf(RouteStopLine(RouteStop.PICKUP, route.pickup, route.pickupDetail),
                        RouteStopLine(RouteStop.DESTINATION, route.dropoff, route.dropoffDetail)))
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                if (model.cancelOffered) TaxidoButton("Zrušiť jazdu", onCancel, Modifier.fillMaxWidth(),
                    TaxidoButtonVariant.DESTRUCTIVE, enabled = model.cancelEnabled)
                TaxidoButton("Načítať aktuálny stav", onRefresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY,
                    enabled = model.refreshEnabled, loading = model.refreshing, loadingLabel = "Obnovujeme stav…")
                onSupport?.let { TaxidoButton("Pomoc a podpora", it, Modifier.fillMaxWidth(), TaxidoButtonVariant.TEXT) }
            }
        }
    }
}

/** The route block every phase ends with; the status above it is still unknown. */
@Composable
internal fun ActiveRideSkeleton() = TaxidoLoadingSkeleton(label = null) {
    TaxidoSkeletonLine(.2f, TaxidoType.button)
    Column { repeat(2) {
        Row(horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md), verticalAlignment = Alignment.CenterVertically) {
            TaxidoSkeletonBlock(Modifier.size(24.dp))
            TaxidoSkeletonLine(.7f, TaxidoType.body, Modifier.weight(1f).heightIn(min = 40.dp).padding(vertical = TaxidoSpacing.sm))
        }
    } }
}

private fun ActiveRideTone.feedback() = when (this) {
    ActiveRideTone.INFO -> TaxidoFeedbackTone.INFO
    ActiveRideTone.SUCCESS -> TaxidoFeedbackTone.SUCCESS
    ActiveRideTone.WARNING -> TaxidoFeedbackTone.WARNING
    ActiveRideTone.ERROR -> TaxidoFeedbackTone.ERROR
}

/** The registration plate is the primary way to recognise the car, so it is the largest text. */
@Composable
private fun ActiveRideVehicleBlock(vehicle: ActiveRideVehicle) {
    val c = LocalTaxidoColors.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        Text("Pridelené vozidlo", style = TaxidoType.button, modifier = Modifier.semantics { heading() })
        Surface(color = c.surfaceAlt, contentColor = c.foreground, shape = MaterialTheme.shapes.small,
            border = BorderStroke(2.dp, c.foreground)) {
            Column(Modifier.padding(horizontal = TaxidoSpacing.base, vertical = TaxidoSpacing.sm)
                .semantics(mergeDescendants = true) { contentDescription = "EČV ${vehicle.registration}" }) {
                Text("EČV", style = TaxidoType.supporting, color = c.mutedForeground)
                Text(vehicle.registration, style = TaxidoType.pageHeading.copy(letterSpacing = 1.sp))
            }
        }
        Text(vehicle.title, style = TaxidoType.sectionHeading)
        vehicle.details?.takeIf { it.isNotBlank() }?.let { Text(it, style = TaxidoType.body, color = c.mutedForeground) }
    }
}

@Composable
private fun ActiveRideDriverRow(driver: ActiveRideDriver, photo: Bitmap?) {
    val c = LocalTaxidoColors.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md),
        verticalAlignment = Alignment.CenterVertically) {
        if (photo == null) TaxidoGlyph(TaxidoIcons.Account)
        else {
            val image = remember(photo) { photo.asImageBitmap() }
            Image(image, "Fotografia vodiča", Modifier.size(48.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(driver.name, style = TaxidoType.button)
            Text(driver.rating, style = TaxidoType.supporting, color = c.mutedForeground)
        }
    }
}

@Composable
private fun ActiveRideLocationRow(location: ActiveRideLocation, zone: ZoneId) {
    val c = LocalTaxidoColors.current
    val (background, foreground) = when (location.notice) {
        DriverLocationNotice.LAST_CONFIRMED, DriverLocationNotice.WAITING -> c.surfaceAlt to c.foreground
        DriverLocationNotice.NETWORK -> c.dangerBackground to c.danger
        else -> c.warningBackground to c.warning
    }
    Surface(color = background, contentColor = foreground, shape = MaterialTheme.shapes.small) {
        Row(Modifier.fillMaxWidth().padding(TaxidoSpacing.base).semantics(mergeDescendants = true) {
            liveRegion = LiveRegionMode.Polite
        }, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            TaxidoGlyph(TaxidoIcons.Place)
            Column(Modifier.weight(1f)) {
                Text(location.text, style = TaxidoType.body)
                location.observedAt?.let {
                    Text("Potvrdené o ${DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(it)}",
                        style = TaxidoType.supporting)
                }
            }
        }
    }
}
