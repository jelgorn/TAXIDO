package eu.taxido.customer

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.ui.design.*
import kotlin.random.Random
import eu.taxido.customer.BookingCase.*
import androidx.compose.ui.semantics.*

/** Synthetic street plan. Coordinates are fractions of the preview viewport. */
@Composable
internal fun BookingMap(modifier: Modifier, route: Boolean = false, back: (() -> Unit)? = null,
    correct: Boolean = false, ride: BookingCase? = null, onMove: () -> Unit = {}) {
    val c = LocalTaxidoColors.current
    val dark = c.surface.luminance() < .5f
    val land = if (dark) Color(0xFF25282B) else Color(0xFFEDEDEB)
    val street = if (dark) Color(0xFF43474A) else Color.White
    val water = if (dark) Color(0xFF203D4B) else Color(0xFFBBDDEB)
    val park = if (dark) Color(0xFF293F35) else Color(0xFFD4E7D7)
    var pan by remember { mutableStateOf(Offset.Zero) }
    val trip = ride == Riding
    val pickupOnly = ride in listOf(Searching, ConfirmCancel, Cancelling, CancelUnknown)
    val car = ride in listOf(Assigned, Arrived, Riding, NoEta, LongIdentity, MinimalIdentity, Stale)
    Box(modifier.fillMaxWidth().clipToBounds().semantics {
        if (ride != null) contentDescription = when {
            trip -> "Vozidlo a cieľ jazdy"
            ride in listOf(Settling, Paid, PaymentUnclear) -> "Trasa dokončenej jazdy"
            ride == Stale -> "Posledná známa poloha vodiča a nástup"
            car -> "Vozidlo a miesto nástupu"
            pickupOnly || ride == NoPosition || ride == Reconnecting -> "Miesto nástupu"
            else -> "Mapa"
        }
    }) {
        Canvas(Modifier.fillMaxSize().pointerInput(Unit) {
            detectDragGestures { change, delta ->
                change.consume()
                val limit = 60.dp.toPx()
                pan = Offset((pan.x + delta.x).coerceIn(-limit, limit), (pan.y + delta.y).coerceIn(-limit, limit))
                onMove()
            }
        }) {
            val w = size.width
            val h = size.height
            fun point(x: Float, y: Float) = Offset(w * x, h * y)
            val stroke = 4.dp.toPx()
            val ink = c.foreground
            drawRect(land)
            translate(pan.x - (if (pickupOnly) w * .22f else 0f), pan.y - (if (pickupOnly) h * .15f else 0f)) {
                val random = Random(21)
                rotate(-19f) {
                    val block = 44.dp.toPx()
                    for (i in -5..16) for (j in -5..25) {
                        val origin = Offset(i * block, j * block)
                        if (random.nextInt(12) == 0) drawRect(park, origin, Size(block, block))
                        else repeat(3) { n ->
                            drawRect(ink.copy(alpha = .035f), origin + Offset(stroke, stroke + n * block / 3),
                                Size(block * random.nextFloat() * .5f + block * .26f, block * .19f))
                        }
                        drawLine(street, origin, origin + Offset(block, 0f), if (j % 4 == 0) stroke else stroke / 2)
                        drawLine(street, origin, origin + Offset(0f, block), if (i % 3 == 0) stroke else stroke / 2)
                    }
                }
                val river = Path().apply {
                    moveTo(-w, h * .65f)
                    cubicTo(w * .5f, h * .53f, w * .28f, h * 1.21f, w * 2, h * .67f)
                }
                drawPath(river, water, style = Stroke(36.dp.toPx()))
                fun road(points: List<Offset>) {
                    val path = Path().apply { moveTo(points[0].x, points[0].y); points.drop(1).forEach { lineTo(it.x, it.y) } }
                    drawPath(path, ink.copy(alpha = .09f), style = Stroke(stroke * 2.5f))
                    drawPath(path, street, style = Stroke(stroke * 2))
                }
                val start = point(.72f, .65f)
                val end = point(.29f, .29f)
                val turn = point(.48f, .46f)
                val bend = point(.40f, .51f)
                road(listOf(point(-.3f,.21f), end, bend, point(.24f,1.6f)))
                road(listOf(point(-.4f,.76f), bend, turn, point(.75f,.30f), point(1.3f,.24f)))
                road(listOf(point(.67f,1.6f), start, point(.83f,-.5f)))
                road(listOf(point(.24f,-.5f), turn, point(.57f,.62f), start, point(1.4f,.47f)))
                val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = c.mutedForeground.toArgb()
                    textSize = 11.dp.toPx()
                }
                drawContext.canvas.nativeCanvas.apply {
                    if (!pickupOnly && h > 150.dp.toPx()) drawText("Staré Mesto", w * .09f, h * .59f, label)
                    if (h > 150.dp.toPx()) drawText("Nivy", w * .79f, h * .45f, label)
                    if (h > 210.dp.toPx()) {
                        if (!pickupOnly) drawText("Hlavná stanica", w * .19f, h * .22f, label)
                        drawText("D U N A J", w * .38f, h * .86f, label)
                        if (!pickupOnly) drawText("Blumentál", w * .56f, h * .30f, label)
                    }
                }
                if (route || trip || ride in listOf(Settling, Paid, PaymentUnclear)) {
                    val path = Path().apply {
                        moveTo(start.x, start.y)
                        lineTo(w * .57f, h * .62f)
                        lineTo(turn.x, turn.y)
                        lineTo(bend.x, bend.y)
                        lineTo(end.x, end.y)
                    }
                    drawPath(path, c.surface, style = Stroke(stroke * 2, join = StrokeJoin.Round))
                    drawPath(path, ink, style = Stroke(stroke, join = StrokeJoin.Round))
                    if (trip) {
                        val travelled = Path().apply {
                            moveTo(start.x, start.y)
                            lineTo(w * .57f, h * .62f)
                            lineTo(turn.x, turn.y)
                        }
                        drawPath(travelled, c.mutedForeground, style = Stroke(stroke, join = StrokeJoin.Round))
                    }
                    drawRect(c.surface, end - Offset(stroke * 2.5f, stroke * 2.5f), Size(stroke * 5, stroke * 5))
                    drawRect(ink, end - Offset(stroke * 2, stroke * 2), Size(stroke * 4, stroke * 4))
                }
                if (route || pickupOnly || (car && !trip) || ride == Reconnecting || ride == NoPosition) {
                    if (!route) drawCircle(TaxidoPalette.Dark.primary, stroke * 4, start)
                    drawCircle(ink, stroke * 2.4f, start)
                    drawCircle(c.surface, stroke * 1.25f, start)
                }
                if (car) {
                    val pos = when (ride) {
                        Riding -> turn
                        Arrived -> point(.57f,.62f)
                        else -> bend
                    }
                    val body = if (ride == Stale) Color.LightGray else TaxidoPalette.Dark.primary
                    rotate(if (trip) -39f else 53f, pos) {
                        fun part(x: Float, y: Float, height: Float, color: Color) {
                            drawRoundRect(color, pos + Offset(-x, y) * stroke, Size(2*x*stroke, height*stroke),
                                androidx.compose.ui.geometry.CornerRadius(stroke))
                        }
                        part(3.2f, -5.3f, 10.6f, Color.White)
                        part(2.8f, -4.9f, 9.8f, Color.Black)
                        part(2.3f, -4.4f, 8.8f, body)
                        part(1.9f, -2.7f, 1.6f, Color.Black)
                        part(1.9f, 2f, 1.2f, Color.Black)
                    }
                }
                if (ride != null) return@translate
                val fix = if (route) point(.66f,.50f) else if (correct) point(.62f,.60f) else center
                val blue = Color(0xFF2878E8)
                drawCircle(blue.copy(alpha = .18f), stroke * 5, fix)
                drawCircle(Color.White, stroke * 2.1f, fix)
                drawCircle(blue, stroke * 1.5f, fix)
            }
            if (correct) {
                drawLine(ink, center, center - Offset(0f, stroke * 6), stroke)
                drawCircle(ink, stroke * 4, center - Offset(0f, stroke * 8))
                drawCircle(c.surface, stroke * 2, center - Offset(0f, stroke * 8))
            }
        }
        if (back != null) Surface(Modifier.padding(12.dp), shape = CircleShape, shadowElevation = 3.dp) {
            TaxidoIconButton(TaxidoIcons.Back, "Späť", action = back)
        }
        Surface(Modifier.align(Alignment.BottomEnd).padding(12.dp), shape = CircleShape, shadowElevation = 3.dp) {
            TaxidoIconButton(TaxidoIcons.MyLocation, "Centrovať mapu") { pan = Offset.Zero; onMove() }
        }
    }
}
