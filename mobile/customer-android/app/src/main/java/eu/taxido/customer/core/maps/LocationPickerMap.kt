package eu.taxido.customer.core.maps

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.*
import eu.taxido.customer.core.ui.design.*
import eu.taxido.customer.feature.route.Coordinates
import kotlin.math.abs
import kotlinx.coroutines.delay

/**
 * The map moves under a fixed pin whose tip sits on the view centre, i.e. on the camera target (the map has no padding).
 * Only a user gesture that really moves the target reports a point; programmatic centring, first load and pure zoom do not.
 */
@Composable
internal fun LocationPickerMap(configured: Boolean, position: Coordinates?, cameraRequest: Long, moved: (Coordinates) -> Unit, modifier: Modifier,
    failure: (Boolean) -> Unit = {}) {
    val anchor by rememberUpdatedState(position?.let { LatLng(it.latitude.toDouble(), it.longitude.toDouble()) })
    val report by rememberUpdatedState(moved)
    // Plain remember: precise coordinates stay out of the saved instance state; the ViewModel keeps the candidate.
    val camera = remember { CameraPositionState(anchor?.let { CameraPosition.fromLatLngZoom(it, 17f) }
        ?: CameraPosition.fromLatLngZoom(LatLng(48.7, 19.5), 7f)) }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val shown = eu.taxido.customer.core.ui.LocalContentShown.current
    LaunchedEffect(shown) {
        if (!shown) return@LaunchedEffect
        failed = false
        delay(15_000); if (!loaded) { failed = true; failure(true) }
    }
    LaunchedEffect(loaded, cameraRequest) {
        val target = anchor
        if (loaded && target != null) camera.move(CameraUpdateFactory.newLatLngZoom(target, maxOf(camera.position.zoom, 17f)))
    }
    LaunchedEffect(camera) {
        var gesture = false
        snapshotFlow { camera.isMoving }.collect { moving ->
            if (moving) gesture = camera.cameraMoveStartedReason == CameraMoveStartedReason.GESTURE
            else if (gesture) {
                gesture = false
                val target = camera.position.target
                val from = anchor
                val changed = from == null || abs(from.latitude - target.latitude) > 0.000005 || abs(from.longitude - target.longitude) > 0.000005
                // A pan across the whole country is not a pickup point yet.
                if (changed && camera.position.zoom >= 13f) Coordinates.from(target.latitude, target.longitude)?.let(report)
            }
        }
    }
    Box(modifier.testTag("picker-map"), contentAlignment = Alignment.Center) {
        if (!configured || failed) Text("Mapa sa nenačítala. Vyhľadajte adresu.", Modifier.padding(TaxidoSpacing.base))
        else {
            GoogleMap(Modifier.matchParentSize(), cameraPositionState = camera,
                uiSettings = MapUiSettings(mapToolbarEnabled = false, myLocationButtonEnabled = false, zoomControlsEnabled = false,
                    rotationGesturesEnabled = false, tiltGesturesEnabled = false, scrollGesturesEnabledDuringRotateOrZoom = false),
                onMapLoaded = { loaded = true; failure(false) })
            // Purely visual: the needle lifts while the map moves and lands back; the chosen point is the camera target.
            val still = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
            val raised = camera.isMoving && !still
            // It rises quickly and falls back with a small bounce, while its shadow shrinks under it.
            val lift by animateDpAsState(if (raised) 20.dp else 0.dp,
                if (raised) TaxidoMotionTokens.standardTween() else spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                label = "pin-lift")
            // The drawables are 48x56 dp with the tip at y = 52: shift them up so the tip is exactly on the centre.
            Image(painterResource(eu.taxido.customer.R.drawable.picker_pin_shadow), null, Modifier.offset(y = (-24).dp).size(48.dp, 56.dp)
                .graphicsLayer {
                    // The shadow is drawn around y = 52 of 56 dp and stays on the ground while the needle is up.
                    transformOrigin = TransformOrigin(0.5f, 52f / 56f)
                    val away = (lift / 20.dp).coerceIn(0f, 1f)
                    scaleX = 1f - 0.4f * away; scaleY = 1f - 0.4f * away; alpha = 1f - 0.4f * away
                })
            Image(painterResource(eu.taxido.customer.R.drawable.picker_pin), null,
                Modifier.offset { IntOffset(0, -(24.dp + lift).roundToPx()) }.size(48.dp, 56.dp).testTag("picker-pin"))
            if (!loaded) Text("Načítavame mapu…", Modifier.align(Alignment.TopCenter).padding(TaxidoSpacing.base))
        }
    }
}
