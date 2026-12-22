package eu.taxido.customer.core.ui.design

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Stable eye geometry; Compose's motion duration scale also handles disabled system animations. */
@Composable
fun PasswordVisibilityToggle(visible: Boolean, enabled: Boolean, toggle: () -> Unit) {
    val slash by animateFloatAsState(if (visible) 0f else 1f, TaxidoMotionTokens.standardTween(), label = "passwordSlash")
    val color = LocalTaxidoColors.current.foreground
    val interactions = remember { MutableInteractionSource() }
    IconButton(onClick = toggle, enabled = enabled, interactionSource = interactions, modifier = Modifier.size(48.dp)
        .taxidoFocusRing(interactions, CircleShape).taxidoPressScale(interactions).semantics {
        contentDescription = if (visible) "Skryť heslo" else "Zobraziť heslo"
    }) {
        Canvas(Modifier.size(24.dp)) {
            val unit = size.width / 24f
            val eye = Path().apply {
                moveTo(2*unit,12*unit)
                cubicTo(6*unit,2.67f*unit,18*unit,2.67f*unit,22*unit,12*unit)
                cubicTo(18*unit,21.33f*unit,6*unit,21.33f*unit,2*unit,12*unit)
                close()
            }
            val tint = color.copy(alpha = if (enabled) color.alpha else color.alpha * .38f)
            drawPath(eye,tint,style = Stroke(1.8f*unit,cap = StrokeCap.Round))
            drawCircle(tint,3*unit,Offset(12*unit,12*unit),style = Stroke(1.8f*unit))
            if (slash > 0f) drawLine(tint,Offset(3*unit,3*unit),Offset((3+18*slash)*unit,(3+18*slash)*unit),1.8f*unit,StrokeCap.Round)
        }
    }
}
