package eu.taxido.customer.feature.booking

import eu.taxido.customer.core.network.RideAction
import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.R
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.rideoptions.rideOptionImage
import eu.taxido.customer.feature.route.displayName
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
    driverPhoto: Bitmap? = null, zone: ZoneId = ZoneId.systemDefault(), onAction: (RideAction) -> Unit = {}) {
    val c = LocalTaxidoColors.current
    val radius = TaxidoDimensions.sheetRadius
    Surface(modifier.fillMaxWidth().testTag(ACTIVE_RIDE_PANEL_TAG), color = c.surface, contentColor = c.foreground,
        shape = RoundedCornerShape(topStart = radius, topEnd = radius), shadowElevation = TaxidoDimensions.sheetElevation) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = TaxidoSpacing.gutter, vertical = TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.base)) {
            RideProgress(model.phase)
            // The server ended the search: the ride is over, so this is an empty state with one way forward.
            if (model.phase == ActiveRidePhase.NO_DRIVER_FOUND) TaxidoEmptyState(model.title, model.supporting,
                illustration = R.drawable.illustration_no_drivers, illustrationSize = 160.dp,
                action = onRetry?.let { { TaxidoButton("Skúsiť znova", it, Modifier.fillMaxWidth()) } })
            else Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs)) {
                Text(model.title, style = TaxidoType.stepHeading,
                    modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                model.supporting?.let { Text(it, style = TaxidoType.body, color = c.mutedForeground) }
            }
            if (model.showLoadingSkeleton) ActiveRideSkeleton()
            model.notices.forEach { TaxidoFormFeedback(it.text, it.tone.feedback()) }
            if (model.vehicleUnverified) Text("Údaje o pridelenom vozidle sa momentálne nedajú overiť.", style = TaxidoType.body)
            RideVehicleDriverCard(model.vehicle, model.driver, driverPhoto.takeIf { model.driver?.photoVerified == true })
            model.location?.let { ActiveRideLocationRow(it, zone) }
            val order = model.order
            if (order != null) RideOrderCard(order, model.route)
            else model.route?.let { ActiveRideRouteBlock(it) }
            Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
                TaxidoButton("Načítať aktuálny stav", onRefresh, Modifier.fillMaxWidth(), TaxidoButtonVariant.SECONDARY,
                    enabled = model.refreshEnabled, loading = model.refreshing, loadingLabel = "Obnovujeme stav…")
                model.actions.forEach { action ->
                    TaxidoButton(action.label(), { onAction(action) }, Modifier.fillMaxWidth(),
                        if (action == RideAction.REPLACEMENT) TaxidoButtonVariant.PRIMARY else TaxidoButtonVariant.SECONDARY,
                        enabled = model.refreshEnabled)
                }
                if (model.cancelOffered) TaxidoButton("Zrušiť jazdu", onCancel, Modifier.fillMaxWidth(),
                    TaxidoButtonVariant.TEXT, enabled = model.cancelEnabled)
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

@Composable
private fun ActiveRideRouteBlock(route: ActiveRideRoute) =
    Column(verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs)) {
        Text("Trasa", style = TaxidoType.supporting, color = LocalTaxidoColors.current.mutedForeground,
            modifier = Modifier.semantics { heading() })
        TaxidoRouteStops(listOf(RouteStopLine(RouteStop.PICKUP, route.pickup, route.pickupDetail),
            RouteStopLine(RouteStop.DESTINATION, route.dropoff, route.dropoffDetail)))
    }

/** The ordered ride in one card: category, price and A → B. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RideOrderCard(order: ActiveRideOrder, route: ActiveRideRoute?) {
    val c = LocalTaxidoColors.current
    Surface(Modifier.fillMaxWidth(), color = c.surface, contentColor = c.foreground, shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, c.divider)) {
        Column(Modifier.padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm), itemVerticalAlignment = Alignment.CenterVertically) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
                    Image(painterResource(order.category.rideOptionImage()), null, Modifier.size(72.dp, 44.dp), contentScale = ContentScale.Fit)
                    Text(order.category.displayName(), style = TaxidoType.button)
                }
                Text(order.price, style = TaxidoType.button)
            }
            route?.let {
                HorizontalDivider(color = c.divider)
                ActiveRideRouteBlock(it)
            }
        }
    }
}

/** How far the server says the ride has got; decorative, the headline below says it in words. */
@Composable
private fun RideProgress(phase: ActiveRidePhase) {
    val c = LocalTaxidoColors.current
    val step = when (phase) {
        ActiveRidePhase.SEARCHING -> 0
        ActiveRidePhase.ASSIGNED -> 1
        ActiveRidePhase.ARRIVED -> 2
        ActiveRidePhase.IN_PROGRESS -> 3
        else -> return
    }
    // While searching, the first segment breathes. With animations off it rests at its faded start value.
    val pulse = if (step == 0) rememberInfiniteTransition(label = "searching").animateFloat(.4f, .4f, infiniteRepeatable(keyframes {
        durationMillis = TaxidoMotionTokens.skeletonMs
        .4f at 0 using TaxidoMotionTokens.standardEasing
        1f at durationMillis / 2 using TaxidoMotionTokens.standardEasing
    }), label = "searchingAlpha") else null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs)) {
        repeat(3) { index ->
            val searching = pulse != null && index == 0
            Box(Modifier.weight(1f).height(4.dp).graphicsLayer { alpha = if (searching) pulse?.value ?: 1f else 1f }
                .clip(CircleShape).background(if (searching || index < step) c.brandAccent else c.surfaceRaised))
        }
    }
}

/** One card to find the car and the driver by. */
@Composable
internal fun RideVehicleDriverCard(vehicle: ActiveRideVehicle?, driver: ActiveRideDriver?, photo: Bitmap?) {
    if (vehicle == null && driver == null) return
    val c = LocalTaxidoColors.current
    Surface(Modifier.fillMaxWidth(), color = c.surface, contentColor = c.foreground, shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, c.divider)) {
        Column(Modifier.padding(TaxidoSpacing.base), verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.md)) {
            vehicle?.let { RideVehicleRow(it) }
            if (vehicle != null && driver != null) HorizontalDivider(color = c.divider)
            driver?.let { RideDriverRow(it, photo) }
        }
    }
}

/** The registration plate is the primary way to recognise the car. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RideVehicleRow(vehicle: ActiveRideVehicle) {
    val c = LocalTaxidoColors.current
    // The plate drops below the car when both do not fit (large fonts, long plates).
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        Column(Modifier.padding(end = TaxidoSpacing.md)) {
            Text(vehicle.title, style = TaxidoType.button)
            vehicle.details?.takeIf { it.isNotBlank() }?.let { Text(it, style = TaxidoType.supporting, color = c.mutedForeground) }
        }
        Surface(color = c.surfaceAlt, contentColor = c.foreground, shape = MaterialTheme.shapes.extraSmall,
            border = BorderStroke(1.5.dp, c.foreground)) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(color = c.mutedForeground, fontSize = 12.sp, fontWeight = FontWeight.Normal)) { append("EČV ") }
                append(vehicle.registration)
            }, Modifier.padding(horizontal = TaxidoSpacing.md, vertical = TaxidoSpacing.sm)
                .semantics { contentDescription = "EČV ${vehicle.registration}" },
                style = TaxidoType.button.copy(letterSpacing = 1.sp))
        }
    }
}

@Composable
private fun RideDriverRow(driver: ActiveRideDriver, photo: Bitmap?) {
    val c = LocalTaxidoColors.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.md),
        verticalAlignment = Alignment.CenterVertically) {
        // Brand yellow keeps black content in both themes.
        if (photo == null) Surface(Modifier.size(48.dp).clearAndSetSemantics {}, color = c.brandAccent,
            contentColor = Color(0xFF111111), shape = CircleShape) {
            Box(contentAlignment = Alignment.Center) {
                if (driver.name == DRIVER_NAME_UNAVAILABLE) TaxidoGlyph(TaxidoIcons.Account)
                else Text(driver.name.take(1).uppercase(), style = TaxidoType.button)
            }
        }
        else {
            val image = remember(photo) { photo.asImageBitmap() }
            Image(image, "Fotografia vodiča", Modifier.size(48.dp).clip(CircleShape), contentScale = ContentScale.Crop)
        }
        Column(Modifier.weight(1f)) {
            Text(driver.name, style = TaxidoType.button)
            if (driver.rating.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.xs)) {
                // Only an average earns a star; "no ratings yet" and a bare count start with a letter.
                if (driver.rating.firstOrNull()?.isDigit() == true) TaxidoGlyph(TaxidoIcons.StarChosen, size = 16.dp)
                Text(driver.rating, style = TaxidoType.supporting, color = c.mutedForeground)
            }
        }
    }
}

/** A quiet note under the card; only a failed load is coloured. */
@Composable
private fun ActiveRideLocationRow(location: ActiveRideLocation, zone: ZoneId) {
    val c = LocalTaxidoColors.current
    val color = if (location.notice == DriverLocationNotice.NETWORK) c.danger else c.mutedForeground
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(TaxidoSpacing.sm)) {
        TaxidoGlyph(TaxidoIcons.Info, Modifier.padding(top = 2.dp), size = 16.dp)
        Column(Modifier.weight(1f)) {
            Text(location.text, style = TaxidoType.supporting, color = color)
            location.observedAt?.let {
                Text("Potvrdené o ${DateTimeFormatter.ofPattern("HH:mm").withZone(zone).format(it)}",
                    style = TaxidoType.supporting, color = color)
            }
        }
    }
}

private fun RideAction.label() = when (this) {
    RideAction.REPLACEMENT -> "Nájsť náhradného vodiča"
    RideAction.END_REQUEST -> "Ukončiť jazdu predčasne"
    RideAction.PROBLEM -> "Nahlásiť problém"
}
