package eu.taxido.mobile.core.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Touch requires a completed drag. Accessibility and keyboard use an explicit activate action. */
@Composable
fun DriverSlideConfirmation(label: String, onConfirm: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, loading: Boolean = false, hint: String? = null) {
    val shape = RoundedCornerShape(12.dp)
    val palette = DriverStyle.palette
    val colors = palette.scheme
    val canConfirm = enabled && !loading
    val thumb = 48.dp
    val padding = 4.dp
    val occupied = with(LocalDensity.current) { (thumb + padding * 2).toPx() }
    val confirm by rememberUpdatedState(onConfirm)
    var displacement by remember(canConfirm, hint) { mutableFloatStateOf(0f) }
    // Visual return only. The drag itself restarts at zero, so a thumb still sliding back cannot complete a new gesture.
    var returning by remember { mutableFloatStateOf(0f) }
    var returnJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    fun release() {
        val from = maxOf(displacement, returning)
        displacement = 0f
        returning = from
        returnJob?.cancel()
        returnJob = scope.launch { animate(from, 0f, animationSpec = DriverMotion.spatial(.5f)) { value, _ -> returning = value } }
    }
    var focused by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .clip(shape).background(colors.surface)
        .border(if (focused) 2.dp else 1.dp, if (focused) palette.focus else colors.outline, shape)
        .semantics(mergeDescendants = true) {
            role = Role.Button
            if (loading) stateDescription = "Potvrdzuje sa"
            else if (hint != null) stateDescription = hint
            if (canConfirm) onClick(label) { confirm(); true } else disabled()
        }
        .onFocusChanged { focused = it.isFocused }
        .onKeyEvent { event ->
            if (canConfirm && event.type == KeyEventType.KeyUp &&
                (event.key == Key.Enter || event.key == Key.DirectionCenter || event.key == Key.Spacebar)) {
                confirm()
                true
            } else false
        }.focusable(canConfirm)
        .pointerInput(canConfirm, hint, occupied) {
            if (!canConfirm) return@pointerInput
            detectHorizontalDragGestures(
                onDragCancel = { release() },
                onDragEnd = {
                    val complete = displacement > 0f && displacement >= size.width - occupied
                    release()
                    if (complete) {
                        DriverHaptics.slideEnd(view)
                        confirm()
                    }
                },
                onHorizontalDrag = { change, distance ->
                    change.consume()
                    displacement = (displacement + distance).coerceIn(0f, (size.width - occupied).coerceAtLeast(0f))
                }
            )
        }.padding(padding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.offset { IntOffset(maxOf(displacement, returning).roundToInt(), 0) }.size(thumb)
            .background(if (canConfirm) TaxidoYellow else palette.disabled, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = colors.onSurface, strokeWidth = 2.dp)
            else DriverIcon(DriverIcons.slide, color = if (canConfirm) TaxidoBlack else palette.onDisabled)
        }
        DriverText(label, 16, true, colors.onSurface, Modifier.weight(1f).padding(horizontal = 12.dp))
    }
}
