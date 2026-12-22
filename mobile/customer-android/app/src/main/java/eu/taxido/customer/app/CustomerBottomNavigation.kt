package eu.taxido.customer.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.abs
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.taxido.customer.core.ui.design.*

/** Translucent fallback: no component blur, map copies or extra platform window. */
@Composable
fun CustomerBottomNavigation(destination: CustomerDestination, home: () -> Unit, rides: () -> Unit, account: () -> Unit, enabled: Boolean = true) {
    val c = LocalTaxidoColors.current
    val shape = RoundedCornerShape(50)
    val selected = when(destination) { CustomerDestination.HOME -> 0; CustomerDestination.ACCOUNT -> 2; else -> 1 }
    val sections = listOf(Triple("Domov",TaxidoIcons.Home to TaxidoIcons.HomeActive,home), Triple("Moje jazdy",TaxidoIcons.Rides to TaxidoIcons.RidesActive,rides),
        Triple("Účet",TaxidoIcons.Account to TaxidoIcons.AccountActive,account))
    BoxWithConstraints(Modifier.widthIn(max = 520.dp).fillMaxWidth().shadow(8.dp,shape,clip=false,ambientColor=Color.Black.copy(alpha=.10f),spotColor=Color.Black.copy(alpha=.12f))
        .clip(shape).background(Brush.verticalGradient(listOf(c.surface.copy(alpha=.9f),c.surfaceAlt.copy(alpha=.82f))))
        .border(1.dp,Brush.verticalGradient(listOf(Color.White.copy(alpha=if(c.surface.luminance()>.5f).65f else .18f),c.border.copy(alpha=.45f))),shape)
        .padding(6.dp).selectableGroup()) {
        val width = maxWidth / 3
        val cellWidth = with(LocalDensity.current) { width.toPx() }
        val direction = if(LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
        val offset = remember { Animatable(cellWidth * selected) }
        val drag = remember { mutableStateOf<Float?>(null) }
        val dragging by remember { derivedStateOf { drag.value != null } }
        val scope = rememberCoroutineScope()
        val actions by rememberUpdatedState(sections.map { it.third })
        val interactive by rememberUpdatedState(enabled)
        val threshold = with(LocalDensity.current) { 1.dp.toPx() }
        LaunchedEffect(selected,cellWidth,dragging) {
            if(dragging) offset.stop()
            else scope.launch {
                // Let Animatable interrupt its current spring so position AND velocity survive retargeting.
                offset.animateTo(cellWidth * selected,TaxidoMotionTokens.spatialSpring(threshold))
            }
        }
        fun settle(commit: Boolean) {
            val released = drag.value ?: return
            scope.launch {
                offset.snapTo(released)
                if(commit) actions[(released/cellWidth).roundToInt().coerceIn(0,2)]()
                drag.value = null
            }
        }
        Box(Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("customer-navigation")
            .pointerInput(cellWidth,direction) {
                detectHorizontalDragGestures(
                    onDragStart={ point -> if(interactive) {
                        val x=if(direction == 1) point.x else size.width-point.x
                        drag.value=(x-cellWidth/2).coerceIn(0f,cellWidth*2)
                    } },
                    onHorizontalDrag={ change,amount ->
                        change.consume()
                        drag.value?.let { drag.value=(it+amount*direction).coerceIn(0f,cellWidth*2) }
                    },
                    onDragEnd={ settle(interactive) },onDragCancel={ settle(false) })
            }) {
        Box(Modifier.matchParentSize()) {
            Box(Modifier.offset { IntOffset((drag.value ?: offset.value).roundToInt(),0) }.testTag("customer-navigation-indicator").width(width).fillMaxHeight()
                .graphicsLayer {
                    // Scale and rounded clipping share one layer.
                    this.shape=shape;clip=true
                    val moving=drag.value==null && abs(offset.targetValue-offset.value)>threshold
                    val stretch=if(moving)TaxidoMotionTokens.navigationStretch(offset.velocity,cellWidth) else 0f
                    scaleX=1f+stretch;scaleY=1f-stretch*.25f
                }.background(c.foreground.copy(alpha=.09f)))
        }
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),verticalAlignment=Alignment.CenterVertically) {
            sections.forEachIndexed { index,(label,icons,action) ->
                CustomerGlassNavigationItem(label,if(selected == index) icons.second else icons.first,selected == index,enabled,action,Modifier.weight(1f))
            }
        }
        }
    }
}


@Composable
private fun CustomerGlassNavigationItem(label: String, icon: Int, active: Boolean, enabled: Boolean, action: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    val c = LocalTaxidoColors.current
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val focused by interactions.collectIsFocusedAsState()
    val press by animateFloatAsState(if(pressed) TaxidoMotionTokens.pressedScale else 1f,
        if(pressed)tween(TaxidoMotionTokens.pressInMs, easing=TaxidoMotionTokens.standardEasing) else TaxidoMotionTokens.pressSpring(),label="navigationPress")
    val scale by animateFloatAsState(if(active) TaxidoMotionTokens.selectedIconScale else 1f,TaxidoMotionTokens.effectsSpring(),label="navigationIcon")
    val tint = animateColorAsState(if(active)c.primary else c.mutedForeground,tween(TaxidoMotionTokens.standardMs,easing=TaxidoMotionTokens.standardEasing),label="navigationTint")
    val emphasis by animateFloatAsState(if(active)1f else 0f,
        tween(TaxidoMotionTokens.standardMs,easing=TaxidoMotionTokens.standardEasing),label="navigationLabel")
    Column(modifier.fillMaxHeight().heightIn(min=56.dp).clip(shape)
        .selectable(active,enabled=enabled,onClick=action,role=Role.Tab,interactionSource=interactions,indication=null)
        .border(if(focused)2.dp else 0.dp,if(focused)c.focus else Color.Transparent,shape)
        .graphicsLayer { scaleX=press;scaleY=press }.padding(horizontal=4.dp,vertical=6.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
        val painter = painterResource(icon)
        Canvas(Modifier.size(24.dp).graphicsLayer { scaleX=scale;scaleY=scale }) {
            with(painter) { draw(size,colorFilter=ColorFilter.tint(tint.value)) }
        }
        Spacer(Modifier.height(3.dp))
        // Both endpoint weights share one fixed label box; crossfade never changes its layout.
        Box(Modifier.fillMaxWidth().testTag("navigation-label-$label").clearAndSetSemantics { text=AnnotatedString(label) }) {
            for(weight in listOf(FontWeight.Normal,FontWeight.Bold)) {
                BasicText(label,Modifier.fillMaxWidth().graphicsLayer { alpha=if(weight==FontWeight.Bold)emphasis else 1f-emphasis },
                    color={tint.value},style=TaxidoType.supporting.copy(fontSize=12.sp,lineHeight=16.sp,
                        fontWeight=weight,textAlign=TextAlign.Center),maxLines=2)
            }
        }
    }
}
