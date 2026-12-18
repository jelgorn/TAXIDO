package eu.taxido.mobile.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val lightConfirmationColors = lightColorScheme(
    primary = Color(0xFF675600),
    surface = Color.White,
    onSurface = Color(0xFF14151A),
    outline = Color(0xFF747681),
    surfaceVariant = Color(0xFFE6E6EB),
    onSurfaceVariant = Color(0xFF50525F)
)

/** Touch requires a completed drag. Accessibility and keyboard use an explicit activate action. */
@Composable
fun DriverSlideConfirmation(label: String, onConfirm: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, loading: Boolean = false, hint: String? = null) {
    val shape = RoundedCornerShape(12.dp)
    val colors = if (isSystemInDarkTheme()) MaterialTheme.colorScheme else lightConfirmationColors
    val canConfirm = enabled && !loading
    val thumb = 48.dp
    val padding = 4.dp
    val occupied = with(LocalDensity.current) { (thumb + padding * 2).toPx() }
    val confirm by rememberUpdatedState(onConfirm)
    var displacement by remember(canConfirm, hint) { mutableFloatStateOf(0f) }
    var focused by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .clip(shape).background(colors.surface)
        .border(if (focused) 2.dp else 1.dp, if (focused) colors.primary else colors.outline, shape)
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
                onDragCancel = { displacement = 0f },
                onDragEnd = {
                    val complete = displacement > 0f && displacement >= size.width - occupied
                    displacement = 0f
                    if (complete) confirm()
                },
                onHorizontalDrag = { change, distance ->
                    change.consume()
                    displacement = (displacement + distance).coerceIn(0f, (size.width - occupied).coerceAtLeast(0f))
                }
            )
        }.padding(padding), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.offset { IntOffset(displacement.roundToInt(), 0) }.size(thumb)
            .background(if (canConfirm) Color(0xFFFFD200) else colors.surfaceVariant, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center) {
            if (loading) CircularProgressIndicator(Modifier.size(20.dp), color = colors.onSurface, strokeWidth = 2.dp)
            else DriverIcon("chevron", color = if (canConfirm) Color(0xFF14151A) else colors.onSurfaceVariant)
        }
        DriverText(label, 16, true, colors.onSurface, Modifier.weight(1f).padding(horizontal = 12.dp))
    }
}
