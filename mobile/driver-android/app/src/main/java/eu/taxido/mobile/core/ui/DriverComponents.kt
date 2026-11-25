package eu.taxido.mobile.core.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import eu.taxido.mobile.R

object DriverStyle {
    val background = Color(0xFF14151A)
    val surface = Color(0xFF202128)
    val raised = Color(0xFF2A2B33)
    val text = Color(0xFFF7F7F9)
    val muted = Color(0xFFADB0BB)
    val brand = Color(0xFF664B68)
    val accent = Color(0xFFC8AFD3)
    val border = Color(0xFF3A3B44)
    val font = FontFamily(Font(R.font.lato_regular, FontWeight.Normal), Font(R.font.lato_bold, FontWeight.Bold), Font(R.font.lato_black, FontWeight.Black))
    fun style(size: Int, bold: Boolean = false, color: Color = text, height: Float = 1.4f) = TextStyle(
        fontFamily = font, fontSize = size.sp, lineHeight = (size * height).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, color = color,
        platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
}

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
fun DriverHeading(text: String, size: Int = 22, modifier: Modifier = Modifier, heavy: Boolean = false, bold: Boolean = false, tracking: Float = if(heavy) -.3f else 0f) {
    Text(text, modifier.semantics { heading() }, style = DriverStyle.style(size, true, height = 1.25f)
        .copy(fontWeight = if (heavy) FontWeight.Black else if(bold) FontWeight.Bold else FontWeight.Normal, letterSpacing = tracking.sp))
}

@Composable
fun DriverIcon(name: String, size: Int = 24, color: Color = DriverStyle.text) {
    val id = when (name) {
        "menu" -> R.drawable.ic_menu; "home" -> R.drawable.ic_home; "earnings" -> R.drawable.ic_earnings
        "logout" -> R.drawable.ic_logout; "info" -> R.drawable.ic_info; "back" -> R.drawable.ic_back
        "user" -> R.drawable.ic_user; "target" -> R.drawable.ic_target; "arrow" -> R.drawable.ic_arrow
        "turn" -> R.drawable.ic_turn; "check" -> R.drawable.ic_check
        "chevron" -> R.drawable.ic_chevron; "car" -> R.drawable.ic_car; "call" -> R.drawable.ic_call
        "eye" -> R.drawable.ic_eye; "date" -> R.drawable.ic_calendar; "pin" -> R.drawable.ic_pin; "wifi" -> R.drawable.ic_wifi
        else -> R.drawable.ic_info
    }
    Icon(painterResource(id), null, Modifier.size(size.dp), tint = color)
}

@Composable
fun DriverIconButton(name: String, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    filled: Boolean = false, enabled: Boolean = true, size: Int = 24) {
    val shape = RoundedCornerShape(12.dp)
    Box(modifier.size(48.dp).then(if (filled) Modifier.background(DriverStyle.raised, shape).border(1.dp, DriverStyle.border, shape) else Modifier)
        .clip(shape).clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) { DriverIcon(name, size) }
}

@Composable
fun DriverButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    secondary: Boolean = false, enabled: Boolean = true, loading: Boolean = false) {
    val shape = RoundedCornerShape(12.dp)
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp).alpha(if (enabled || loading) 1f else .48f)
        .background(if(pressed) Color(0xFF765779) else if (secondary) DriverStyle.raised else DriverStyle.brand, shape)
        .border(1.dp, if (secondary) Color(0xFF50515C) else Color.Transparent, shape)
        .clip(shape).clickable(interactionSource = interactions, indication = null, enabled = enabled && !loading, role = Role.Button, onClick = onClick)
        .semantics { if (loading) stateDescription = "Načítava sa" }
        .padding(14.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (loading) { CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp); Spacer(Modifier.width(10.dp)) }
        DriverText(label, 17, true, Color.White, height = 1.4f)
    }
}

@Composable
fun DriverTextButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    color: Color = DriverStyle.text, enabled: Boolean = true, size: Int = 16) {
    Box(modifier.heightIn(min = 48.dp).alpha(if (enabled) 1f else .48f)
        .clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) { DriverText(label, size, true, color) }
}

@Composable
fun DriverTextField(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier,
    placeholder: String = "", password: Boolean = false, visible: Boolean = false,
    onVisible: (() -> Unit)? = null, enabled: Boolean = true, profile: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text, imeAction: ImeAction = ImeAction.Done,
    keyboardActions: KeyboardActions = KeyboardActions.Default, error: String? = null,
    focusRequester: FocusRequester? = null) {
    val requester = focusRequester ?: remember { FocusRequester() }
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val bringIntoView = remember { BringIntoViewRequester() }
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    val borderColor = when {
        !enabled -> DriverStyle.border
        error != null -> MaterialTheme.colorScheme.error
        focused -> MaterialTheme.colorScheme.primary
        else -> Color(0xFF50515C)
    }
    LaunchedEffect(focused, imeBottom, error) {
        if (focused) bringIntoView.bringIntoView()
    }
    val context = LocalContext.current
    val date = label == "Dátum narodenia" || label == "Platnosť do"
    fun pickDate() {
        val today = java.util.Calendar.getInstance()
        android.app.DatePickerDialog(context, { _, y, m, d -> onValue("%02d. %02d. %04d".format(d,m+1,y)) }, today.get(java.util.Calendar.YEAR), today.get(java.util.Calendar.MONTH), today.get(java.util.Calendar.DAY_OF_MONTH)).also {
            if (label == "Dátum narodenia") it.datePicker.maxDate = System.currentTimeMillis() else it.datePicker.minDate = System.currentTimeMillis()
        }.show()
    }
    Column(modifier.fillMaxWidth().bringIntoViewRequester(bringIntoView)) {
        DriverText(label, 14, !profile, if (profile) Color(0xFFD8D6DF) else DriverStyle.text,
            Modifier.clickable(enabled = enabled) { if(date) pickDate() else requester.requestFocus() })
        Spacer(Modifier.height(8.dp))
        val shape = RoundedCornerShape(10.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = if (profile) 52.dp else 56.dp)
            .background(DriverStyle.surface, shape).border(if (focused && enabled) 2.dp else 1.dp, borderColor, shape).padding(start = 14.dp, end = if (onVisible == null && !date) 14.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value, onValue, Modifier.weight(1f).focusRequester(requester).padding(vertical = 14.dp).semantics { contentDescription = label; error?.let { error(it) }; if(password) contentType = ContentType.Password else if(keyboardType == KeyboardType.Email) contentType = ContentType.EmailAddress },
                enabled = enabled, readOnly = date, singleLine = true, textStyle = DriverStyle.style(14, color = if (enabled) DriverStyle.text else DriverStyle.muted),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(DriverStyle.accent),
                interactionSource = interactions,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
                keyboardActions = keyboardActions,
                visualTransformation = if (password && !visible) PasswordVisualTransformation() else VisualTransformation.None,
                decorationBox = { inner -> Box { if (value.isEmpty()) DriverText(if(date) "dd. mm. rrrr" else placeholder, 14, color = if(date) DriverStyle.text else Color(0xFF989BA6)); inner() } })
            if (date) DriverIconButton("date", "Vybrať dátum", { pickDate() }, Modifier.width(36.dp), enabled = enabled, size = 16)
            if (onVisible != null) DriverIconButton("eye", if (visible) "Skryť heslo" else "Zobraziť heslo", onVisible, enabled = enabled, size = 24)
        }
    }
}

@Composable
fun VehicleIllustration(category: String = "Economy", width: Int = 56, height: Int = 34) {
    Image(painterResource(when (category) { "Business", "First Class" -> R.drawable.vehicle_business; "XX7" -> R.drawable.vehicle_xxl; else -> R.drawable.vehicle_economy }),
        null, Modifier.size(width.dp, height.dp))
}

@Composable
fun StopMarker(destination: Boolean, size: Int = 28) {
    Canvas(Modifier.size(size.dp)) {
        val s = this.size.width / 32f
        if (!destination) {
            drawCircle(DriverStyle.accent.copy(alpha = .13f), 12*s)
            drawCircle(DriverStyle.accent, 8*s, style = androidx.compose.ui.graphics.drawscope.Stroke(2*s))
            drawCircle(DriverStyle.accent, 3*s)
        } else {
            val path = androidx.compose.ui.graphics.Path().apply { moveTo(16*s,29*s); cubicTo(7*s,19*s,7*s,16*s,7*s,12*s); cubicTo(7*s,0f,25*s,0f,25*s,12*s); cubicTo(25*s,19*s,16*s,29*s,16*s,29*s); close() }
            drawPath(path, Color(0xFFD6C9DD))
            val flag = androidx.compose.ui.graphics.Path().apply { moveTo(12*s,8*s); lineTo(12*s,19*s); moveTo(12*s,9*s); lineTo(20*s,9*s); lineTo(18*s,12*s); lineTo(20*s,15*s); lineTo(12*s,15*s) }
            drawPath(flag, Color(0xFF2C2331), style = androidx.compose.ui.graphics.drawscope.Stroke(1.7f*s))
        }
    }
}

@Composable
fun RouteStopRow(label: String, value: String, destination: Boolean = false, metric: String? = null, modifier: Modifier = Modifier, compact: Boolean = false) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if(compact) 10.dp else 12.dp)) {
        Box(Modifier.padding(top=if(compact) 2.dp else 0.dp)) { StopMarker(destination,if(compact) 24 else 28) }
        Column(Modifier.weight(1f)) {
            DriverText(label, 13, color = if(compact) DriverStyle.muted else Color(0xFFB8B4C0)); Spacer(Modifier.height(if(compact) 2.dp else 4.dp)); DriverText(value, 16, true, height = 1.4f)
            if (metric != null) { Spacer(Modifier.height(6.dp)); Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DriverText(metric.substringBefore(" · "),16,true,color=Color(0xFFD9C4E3),modifier = Modifier.alignByBaseline(),height = 1.3f)
                if(metric.contains(" · ")) DriverText("· "+metric.substringAfter(" · "),14,color = Color(0xFFC1BDC9),modifier = Modifier.alignByBaseline(),height = 1.3f)
            } }
        }
    }
}

@Composable
fun DriverFeedback(kind: String, message: String? = null) {
    val label = message ?: when (kind) { "connection" -> "Bez pripojenia"; "server" -> "Server nedostupný"; "gps" -> "Poloha nedostupná"; "pending" -> "Overujeme stav jazdy…"; else -> kind }
    Row(Modifier.fillMaxWidth().heightIn(min=40.dp).background(DriverStyle.raised, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 10.dp)
        .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DriverIcon(if (kind == "connection") "wifi" else "info", 16, DriverStyle.muted); DriverText(label, 13, color = DriverStyle.muted)
    }
}

@Composable
fun RideDetailsButton(expanded: Boolean, click: () -> Unit) {
    Row(Modifier.heightIn(min=48.dp).background(DriverStyle.raised,RoundedCornerShape(10.dp))
        .clickable(role=Role.Button,onClick=click).padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        DriverText(if(expanded) "Zbaliť" else "Podrobnosti",14)
        Box(Modifier.rotate(if(expanded) -90f else 0f)) { DriverIcon("chevron",16) }
    }
}

@Composable
fun RetryAction(kind: String, retry: () -> Unit, gps: () -> Unit) {
    if(kind in setOf("connection","server","gps","pending")) Box(Modifier.fillMaxWidth().heightIn(min=48.dp)
        .clickable(role=Role.Button,onClick=if(kind=="gps") gps else retry),contentAlignment=Alignment.CenterStart) {
        DriverText(when(kind) { "connection" -> "Obnoviť pripojenie"; "gps" -> "Zapnúť polohu"; "pending" -> "Overiť pôvodný príkaz"; else -> "Skúsiť znova" },14,true,DriverStyle.accent)
    }
}

@Composable
fun DriverBrand(size: Int = 29) {
    Row {
        Text("TAXIDO",style=DriverStyle.style(size,true,height=1.1f).copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Black,letterSpacing=(-.8).sp))
        Text(".",style=DriverStyle.style(size,true,Color(0xFFC2A8CA),height=1.1f).copy(fontWeight=androidx.compose.ui.text.font.FontWeight.Black,letterSpacing=(-.8).sp))
    }
    DriverText("DRIVER", if(size==29) 11 else 10, color = DriverStyle.muted, height = 1.1f)
}


@Composable
fun DriverAvatar(name: String, size: Int = 52) {
    Box(Modifier.size(size.dp).background(Color(0xFF39303F),RoundedCornerShape(size.dp)),contentAlignment = Alignment.Center) {
        DriverText(if (name == "—") "—" else name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() },if(size==40) 16 else 20,color = Color(0xFFDAC5E3))
    }
}
