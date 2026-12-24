package eu.taxido.mobile.core.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import eu.taxido.mobile.R

object DriverStyle {
    internal val palette @Composable get() = driverPalette(isSystemInDarkTheme())
    val background @Composable get() = palette.scheme.background
    val surface @Composable get() = palette.scheme.surface
    val raised @Composable get() = palette.scheme.surfaceVariant
    val text @Composable get() = palette.scheme.onSurface
    val muted @Composable get() = palette.scheme.onSurfaceVariant
    val accent @Composable get() = palette.scheme.primary
    val border @Composable get() = palette.scheme.outlineVariant
    internal val neutralArtwork = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
    val font = FontFamily(Font(R.font.lato_regular, FontWeight.Normal), Font(R.font.lato_bold, FontWeight.Bold), Font(R.font.lato_black, FontWeight.Black))
    fun style(size: Int, bold: Boolean = false, color: Color = Color.Unspecified, height: Float = 1.4f) = TextStyle(
        fontFamily = font, fontSize = size.sp, lineHeight = (size * height).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color,
        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
}

/** Main sections have no [back]: the navigation pill is their only navigation. */
@Composable
internal fun DriverSectionHeader(title: String, back: (() -> Unit)? = null, action: @Composable () -> Unit = {}) {
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (back != null) DriverIconButton(DriverIcons.back, "Späť", back)
        DriverHeading(title, 22, Modifier.weight(1f).semantics { heading() }, heavy = true)
        action()
    }
}

/** The one visible alternative to the pull gesture, so nobody depends on a swipe. */
@Composable
internal fun DriverRefreshAction(label: String, refresh: () -> Unit, enabled: Boolean = true) =
    DriverIconButton(DriverIcons.refresh, label, refresh, enabled = enabled)

@Composable
fun DriverPanel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    Column(modifier.fillMaxWidth().background(DriverStyle.surface,shape).border(1.dp,DriverStyle.border,shape).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp),content=content)
}

@Composable
fun DriverText(text: String, size: Int = 16, bold: Boolean = false, color: Color = DriverStyle.text,
    modifier: Modifier = Modifier, height: Float = 1.4f) {
    Text(text, modifier, style = DriverStyle.style(size, bold, color, height))
}

@Composable
fun DriverHeading(text: String, size: Int = 22, modifier: Modifier = Modifier, heavy: Boolean = false, bold: Boolean = false, tracking: Float = if(heavy) -.3f else 0f,
    color: Color = DriverStyle.text) {
    Text(text, modifier.semantics { heading() }, style = DriverStyle.style(size, true, color, height = 1.25f)
        .copy(fontWeight = if (heavy) FontWeight.Black else if(bold) FontWeight.Bold else FontWeight.Normal, letterSpacing = tracking.sp))
}

/** Decorative: the text or button next to it carries the meaning. Icons come from [DriverIcons]. */
@Composable
fun DriverIcon(@DrawableRes icon: Int, size: Int = 24, color: Color = DriverStyle.text) {
    Icon(painterResource(icon), null, Modifier.size(size.dp), tint = color)
}

@Composable
fun DriverIconButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    filled: Boolean = false, enabled: Boolean = true, size: Int = 24, color: Color = DriverStyle.text) {
    val shape = RoundedCornerShape(12.dp)
    val palette = DriverStyle.palette
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    Box(modifier.size(48.dp)
        .driverClickable(shape, enabled, label = label, interactions = interactions, onClick = onClick)
        .then(if (filled) Modifier.background(if (enabled) palette.scheme.secondary else palette.disabled, shape) else Modifier)
        .border(if (focused) 2.dp else 1.dp, when {
            focused -> palette.focus
            filled && enabled -> palette.scheme.outline
            else -> Color.Transparent
        }, shape)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        DriverIcon(icon, size, if (enabled) color else palette.onDisabled)
    }
}

/** While [loading], [label] says what is happening; the button keeps its size and ignores taps. */
@Composable
fun DriverButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    secondary: Boolean = false, enabled: Boolean = true, loading: Boolean = false, destructive: Boolean = false) {
    val shape = RoundedCornerShape(12.dp)
    val palette = DriverStyle.palette
    val colors = palette.scheme
    val interactions = remember { MutableInteractionSource() }
    val pressed = rememberDriverPress(interactions)
    val focused by interactions.collectIsFocusedAsState()
    val disabled = !enabled && !loading
    val container = when {
        disabled -> palette.disabled
        destructive -> palette.destructive
        secondary -> colors.secondary
        else -> colors.primary
    }
    val pressedContainer = when {
        disabled -> palette.disabled
        destructive -> palette.destructivePressed
        secondary -> palette.secondaryPressed
        else -> palette.primaryPressed
    }
    val foreground = when {
        disabled -> palette.onDisabled
        destructive -> Color.White
        secondary -> colors.onSecondary
        else -> colors.onPrimary
    }
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp)
        .clickable(interactionSource = interactions, indication = null,
            enabled = enabled && !loading, role = Role.Button, onClick = onClick)
        .semantics { if (loading) { liveRegion = LiveRegionMode.Polite; progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate } }
        .driverPress(pressed).clip(shape)
        .drawBehind { drawRect(lerp(container, pressedContainer, pressed.value)) }
        .border(if (focused) 2.dp else 1.dp, when {
            focused -> if (secondary) palette.focus else foreground
            secondary && !disabled -> colors.outline
            else -> Color.Transparent
        }, shape)
        .padding(14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (loading) { CircularProgressIndicator(Modifier.size(20.dp).clearAndSetSemantics { }, color = foreground, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)) }
        DriverText(label, 17, true, foreground, height = 1.4f)
    }
}

@Composable
fun DriverTextButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    color: Color = DriverStyle.text, enabled: Boolean = true, size: Int = 16) {
    val palette = DriverStyle.palette
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.heightIn(min = 48.dp)
        .driverClickable(shape, enabled, interactions = interactions, onClick = onClick)
        .then(if (focused) Modifier.border(2.dp, palette.focus, shape) else Modifier)
        .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) { DriverText(label, size, true, if (enabled) color else palette.onDisabled) }
}

/** [error] marks the field; [showError] also prints it below. Leave it off when the form shows one shared message. */
@Composable
fun DriverTextField(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", password: Boolean = false, enabled: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Done,
    keyboardActions: KeyboardActions = KeyboardActions.Default, error: String? = null,
    focusRequester: FocusRequester? = null, showError: Boolean = false, onBlur: () -> Unit = {}) {
    var visible by remember { mutableStateOf(false) }
    val requester = focusRequester ?: remember { FocusRequester() }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val bringIntoView = remember { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val palette = DriverStyle.palette
    // An error stays visible while the field is focused; focus is then shown by the thicker border.
    val borderColor by animateColorAsState(when {
        !enabled -> DriverStyle.border
        error != null -> palette.scheme.error
        focused -> palette.focus
        else -> palette.scheme.outline
    }, DriverMotion.state(), label = "fieldBorder")
    val left by rememberUpdatedState(onBlur)
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(focused) {
        if (entered && !focused) left()
        entered = focused
    }
    LaunchedEffect(focused, imeBottom, error) {
        if (focused) bringIntoView.bringIntoView()
    }
    Column(modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView)) {
        DriverText(label, 14, true, if (enabled) DriverStyle.text else palette.onDisabled,
            Modifier.clip(RoundedCornerShape(4.dp)).clickable(enabled = enabled) { requester.requestFocus() })
        Spacer(Modifier.height(8.dp))
        val shape = RoundedCornerShape(10.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .background(if (enabled) DriverStyle.surface else palette.disabled, shape).border(if (focused && enabled) 2.dp else 1.dp, borderColor, shape).padding(start = 14.dp, end = if (!password) 14.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value, onValue, Modifier.weight(1f).focusRequester(requester).padding(vertical = 14.dp).semantics { contentDescription = label; error?.let { error(it) }; if(password) contentType = ContentType.Password else if(keyboardType == KeyboardType.Email) contentType = ContentType.EmailAddress },
                enabled = enabled, singleLine = true, textStyle = DriverStyle.style(16, color = if (enabled) DriverStyle.text else DriverStyle.muted),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(DriverStyle.accent),
                interactionSource = interactions,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = keyboardActions,
                visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
                decorationBox = { inner -> Box { if (value.isEmpty()) DriverText(placeholder, 16, color = DriverStyle.muted); inner() } })
            if (password) PasswordVisibilityToggle(visible, enabled) { visible = !visible }
        }
        if (showError && error != null) {
            Spacer(Modifier.height(6.dp))
            DriverText(error, 13, color = palette.scheme.error, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}

@Composable
fun VehicleIllustration(category: String = "Economy", width: Int = 56, height: Int = 34) {
    Image(painterResource(when (category) { "Business", "First Class" -> R.drawable.vehicle_business; "XXL" -> R.drawable.vehicle_xxl; else -> R.drawable.vehicle_economy }),
        null, Modifier.size(width.dp, height.dp), colorFilter = DriverStyle.neutralArtwork)
}

/** Distance between two connected stops. */
val stopSpacing = 12.dp

/** Pickup is a circle with an inner dot, the destination a pin. It never stands for the driver's own position. */
@Composable
fun StopMarker(destination: Boolean, size: Int = 28) =
    DriverIcon(if (destination) DriverIcons.destination else DriverIcons.pickup, size)

/** [connected] draws a quiet dashed line down to the next stop, which must follow after [stopSpacing]. */
@Composable
fun RouteStopRow(label: String, value: String, destination: Boolean = false, metric: String? = null, modifier: Modifier = Modifier, compact: Boolean = false,
    connected: Boolean = false) {
    val line = DriverStyle.palette.scheme.outline
    val marker = if (compact) 24.dp else 28.dp
    Row(modifier.fillMaxWidth().then(if (!connected) Modifier else Modifier.drawBehind {
        val x = marker.toPx() / 2
        drawLine(line, androidx.compose.ui.geometry.Offset(x, marker.toPx() + 6.dp.toPx()), androidx.compose.ui.geometry.Offset(x, size.height + stopSpacing.toPx()), 1.5.dp.toPx(),
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
    }), horizontalArrangement = Arrangement.spacedBy(if(compact) 10.dp else 12.dp)) {
        Box(Modifier.padding(top=if(compact) 2.dp else 0.dp)) { StopMarker(destination,if(compact) 24 else 28) }
        Column(Modifier.weight(1f)) {
            DriverText(label, 13, color = DriverStyle.muted); Spacer(Modifier.height(if(compact) 2.dp else 4.dp)); DriverText(value, 16, true, height = 1.4f)
            if (metric != null) { Spacer(Modifier.height(6.dp)); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DriverText(metric.substringBefore(" · "),16,true,modifier = Modifier.alignByBaseline(),height = 1.3f)
                if(metric.contains(" · ")) DriverText("· "+metric.substringAfter(" · "),14,color = DriverStyle.muted,modifier = Modifier.alignByBaseline(),height = 1.3f)
            } }
        }
    }
}

@Composable
fun DriverFeedback(kind: String, message: String? = null) {
    val label = message ?: when (kind) {
        "connection" -> "Bez pripojenia"
        "server" -> "Služba je dočasne nedostupná."
        "gps" -> "Poloha nie je dostupná."
        "pending" -> "Poslednú zmenu sa zatiaľ nepodarilo potvrdiť."
        "expired" -> "Čas na prijatie ponuky uplynul."
        else -> "Overujeme stav jazdy…"
    }
    val palette = DriverStyle.palette
    val (surface, text) = when (kind) {
        "server", "operation" -> palette.scheme.errorContainer to palette.scheme.onErrorContainer
        "connection", "gps", "expired" -> palette.warningSurface to palette.warning
        else -> palette.scheme.surfaceVariant to palette.scheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().heightIn(min=40.dp).background(surface, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 10.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DriverIcon(when (kind) {
            "connection" -> DriverIcons.offline
            "gps" -> DriverIcons.locationOff
            "server", "operation" -> DriverIcons.error
            else -> DriverIcons.info
        }, 20, text); DriverText(label, 13, color = text)
    }
}

@Composable
fun RideDetailsButton(expanded: Boolean, click: () -> Unit) {
    val turn by animateFloatAsState(if(expanded) -90f else 0f, DriverMotion.state(), label = "detailsChevron")
    Row(Modifier.heightIn(min=48.dp).driverClickable(RoundedCornerShape(10.dp),onClick=click)
        .background(DriverStyle.raised).padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        DriverText(if(expanded) "Zbaliť" else "Podrobnosti",14)
        Box(Modifier.rotate(turn)) { DriverIcon(DriverIcons.open, 16) }
    }
}

@Composable
fun RetryAction(kind: String, retry: () -> Unit, gps: () -> Unit, enabled: Boolean = true) {
    if(kind in setOf("connection","server","gps","pending")) Box(Modifier.fillMaxWidth().heightIn(min=48.dp)
        // The integration gate finds an unfinished command by this id on whichever screen offers the check.
        .then(if (kind == "pending") Modifier.testTag("driver-pending-command") else Modifier)
        .driverClickable(RoundedCornerShape(8.dp), enabled, onClick=if(kind=="gps") gps else retry),contentAlignment=Alignment.CenterStart) {
        DriverText(when(kind) { "connection", "server" -> "Obnoviť stav"; "gps" -> "Zapnúť polohu"; else -> "Overiť poslednú zmenu" },14,true,
            if (enabled) DriverStyle.accent else DriverStyle.muted)
    }
}

@Composable
fun DriverBrand(size: Int = 29) {
    DriverWordmark(size)
    DriverText("DRIVER", if(size==29) 11 else 10, color = DriverStyle.muted, height = 1.1f)
}

@Composable
internal fun DriverWordmark(size: Int, modifier: Modifier = Modifier) {
    val asset = if (isSystemInDarkTheme()) R.drawable.taxido_wordmark_dark else R.drawable.taxido_wordmark_light
    val height = with(LocalDensity.current) { (size * 1.1f).sp.toDp() }
    Image(painterResource(asset), "TAXIDO", modifier.height(height).aspectRatio(923f / 232f))
}

@Composable
fun DriverAvatar(name: String, size: Int = 52) {
    Box(Modifier.size(size.dp).background(DriverStyle.raised,RoundedCornerShape(size.dp)),contentAlignment = Alignment.Center) {
        DriverText(if (name == "—") "—" else name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() },if(size==40) 16 else 20)
    }
}
