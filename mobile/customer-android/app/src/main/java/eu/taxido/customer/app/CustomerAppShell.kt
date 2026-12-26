package eu.taxido.customer.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.offset
import androidx.core.view.HapticFeedbackConstantsCompat
import androidx.core.view.ViewCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.maps.CustomerHomeMapState
import eu.taxido.customer.core.maps.LocalCustomerHomeMapState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.ui.LocalContentShown
import eu.taxido.customer.core.ui.SupportContact
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.core.ui.design.*

private const val ENTER_VEIL = .6f
private val mainSections = listOf(CustomerDestination.HOME, CustomerDestination.ACTIVE_BOOKINGS, CustomerDestination.ACCOUNT)

private fun CustomerDestination.depth() = if (isMainSection()) 0 else if (this == CustomerDestination.BOOKING_CONFIRMATION) 2 else 1
/** Screens that can host the native map only fade: its surface must not slide. */
private fun CustomerDestination.slides() = this != CustomerDestination.HOME && this != CustomerDestination.ROUTE && this != CustomerDestination.BOOKING_DETAIL

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomerAppShell(
    session: SessionState, navigation: CustomerNavigation, shell: CustomerShellViewModel,
    logout: () -> Unit, recover: () -> Unit, forget: () -> Unit,
    home: @Composable () -> Unit, route: @Composable () -> Unit,
    profile: @Composable () -> Unit, account: @Composable () -> Unit, booking: @Composable () -> Unit = {}, rides: @Composable () -> Unit = {},
    accountRoot: @Composable () -> Unit = profile, extra: @Composable (CustomerDestination) -> Unit = {},
    revalidate: () -> Unit = recover,
    away: Boolean = false,
) {
    val retained = shell.retains(session)
    val owned = session.customerAccess() || retained
    val visibleNavigation = if (retained || shell.matches(session)) navigation else CustomerNavigation()
    val section = if (owned) visibleNavigation.section() else null
    // Immediate render gate uses the current session, never the previous navigation permission.
    SideEffect { shell.session(session) }
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            val density = LocalDensity.current
            val view = LocalView.current
            // Scroll and camera outlive a same-epoch re-check in memory only; a new epoch or lost access drops them.
            val holder = key(session.epoch, owned) { rememberSaveableStateHolder() }
            val homeMap = remember(session.epoch, owned) { CustomerHomeMapState() }
            // Home starts fresh after a re-check, so a failed map is tried again. A Home that stays composed retries by itself.
            if (retained) SideEffect {
                if (visibleNavigation.destination != CustomerDestination.HOME) holder.removeState(CustomerDestination.HOME)
                homeMap.failed = false
            }
            var barHeight by remember { mutableIntStateOf(with(density) { 68.dp.roundToPx() }) }
            val showBar = section != null && !WindowInsets.isImeVisible
            fun go(target: CustomerDestination) {
                // Confirms the switch of section only; older Android versions get the closest supported tick.
                if (target != section) ViewCompat.performHapticFeedback(view, HapticFeedbackConstantsCompat.SEGMENT_TICK)
                if (target == CustomerDestination.ACTIVE_BOOKINGS) shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) else shell.open(target)
            }
            val ime = WindowInsets.ime
            val systemBar = WindowInsets.navigationBars
            // The keyboard replaces the pill's space continuously, so the content never jumps.
            Box(Modifier.fillMaxSize().layout { measurable, constraints ->
                val keyboard = (ime.getBottom(this) - systemBar.getBottom(this)).coerceAtLeast(0)
                val reserved = if (section == null) 0 else (barHeight - keyboard).coerceAtLeast(0)
                val content = measurable.measure(constraints.offset(vertical = -reserved))
                layout(content.width, content.height + reserved) { content.place(0, 0) }
            }) {
            // One call site for the owner's screens: a re-check of the same owner covers them instead of removing them.
            if (owned) key(session.epoch) {
                ProtectedContent(verified = session.customerAccess(), away = away) {
                    BackHandler(LocalContentShown.current && visibleNavigation.destination != CustomerDestination.HOME) { shell.back() }
                    val destination = visibleNavigation.destination
                    val scope = rememberCoroutineScope()
                    val background = LocalTaxidoColors.current.background
                    val direction = if(LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
                    val swipe = remember { mutableFloatStateOf(0f) }
                    var settling by remember { mutableStateOf<Job?>(null) }
                    fun settle() { settling = scope.launch { animate(swipe.floatValue,0f,animationSpec=TaxidoMotionTokens.spatialSpring(1f)) { value,_ -> swipe.floatValue=value } } }
                    val threshold = with(density) { 56.dp.toPx() }
                    val swipeEnabled = destination.isMainSection() && !WindowInsets.isImeVisible
                    val sectionGesture = if(swipeEnabled) Modifier.pointerInput(destination,direction) {
                        detectHorizontalDragGestures(
                            onDragStart={ settling?.cancel() },
                            onHorizontalDrag={ change,amount -> change.consume();swipe.floatValue+=amount },
                            onDragCancel={ settle() },
                            onDragEnd={
                                val index=mainSections.indexOf(section)
                                val amount=swipe.floatValue*direction
                                val target=mainSections.getOrNull(if(amount < -threshold)index+1 else if(amount > threshold)index-1 else index)
                                if(target != null && target != section) go(target) else settle()
                            })
                    } else Modifier
                    // One incoming screen, never two copies: a veil fades out above it, so the native map is not animated.
                    val origin = remember { arrayOf(destination) }
                    val still = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
                    val entering = remember(destination) { Animatable(if(still || origin[0] == destination)1f else 0f) }
                    val slide = remember(destination) {
                        val change=(destination.depth()-origin[0].depth()).coerceIn(-1,1)
                        origin[0]=destination
                        if(destination.slides())change*direction else 0
                    }
                    LaunchedEffect(destination) {
                        settling?.cancel();swipe.floatValue=0f
                        entering.animateTo(1f,TaxidoMotionTokens.screenTween())
                    }
                    Box(Modifier.fillMaxSize()
                        .testTag("customer-section-content").then(sectionGesture)
                        .drawWithContent {
                            drawContent()
                            val veil=(1f-entering.value)*ENTER_VEIL
                            if(veil>0f) drawRect(background,alpha=veil)
                        }
                        .graphicsLayer { translationX=(swipe.floatValue*.12f).coerceIn(-threshold*.6f,threshold*.6f)+slide*(1f-entering.value)*24.dp.toPx() }) {
                    CompositionLocalProvider(LocalCustomerHomeMapState provides homeMap) {
                    holder.SaveableStateProvider(visibleNavigation.destination) {
                    when (visibleNavigation.destination) {
                        CustomerDestination.HOME -> home()
                        CustomerDestination.ROUTE -> route()
                        CustomerDestination.PROFILE -> profile()
                        CustomerDestination.ACCOUNT -> accountRoot()
                        CustomerDestination.NOTIFICATIONS, CustomerDestination.SETTINGS, CustomerDestination.SUPPORT -> extra(visibleNavigation.destination)
                        CustomerDestination.BOOKING_CONFIRMATION -> booking()
                        CustomerDestination.ACTIVE_BOOKINGS, CustomerDestination.BOOKING_HISTORY, CustomerDestination.BOOKING_DETAIL -> rides()
                    }
                    }
                    }
                    }
                }
            }
            when (session.status) {
                SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING -> CustomerSessionPanel("Overujeme prihlásenie", "Chvíľu strpenia, overujeme vaše prihlásenie.", busy = true,
                    brand = !owned)
                SessionStatus.REVALIDATING -> CustomerSessionPanel("Obnovujeme pripojenie", when (navigation.destination) {
                    CustomerDestination.BOOKING_DETAIL -> "Overujeme aktuálny stav jazdy."
                    CustomerDestination.BOOKING_CONFIRMATION -> "Overujeme výsledok platby."
                    else -> "Chvíľu strpenia, overujeme vaše prihlásenie."
                }, busy = true, brand = !owned)
                SessionStatus.UNAVAILABLE -> CustomerSessionPanel(
                    when (session.failure) {
                        eu.taxido.customer.core.network.Failure.NETWORK -> "Bez internetového pripojenia"
                        else -> "Služba je dočasne nedostupná"
                    }, "Vaše údaje zostávajú zachované. Po obnovení pripojenia budete pokračovať tam, kde ste skončili.",
                ) {
                    TaxidoButton("Skúsiť znova", revalidate)
                    TaxidoButton("Odhlásiť sa", logout, variant = TaxidoButtonVariant.TEXT)
                    SupportContact()
                }
                SessionStatus.LOGGING_OUT -> CustomerSessionPanel("Odhlasujeme vás", "Chvíľu strpenia, ukončujeme vaše prihlásenie.", busy = true)
                SessionStatus.AUTHENTICATED -> if (!session.customerAccess())
                    CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                    else if (away) CustomerPrivacyCover()
                SessionStatus.ROLE_DENIED -> CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Tento účet nemá zákaznícky prístup. Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                SessionStatus.SESSION_EXPIRED -> CustomerSessionPanel("Prihlásenie treba obnoviť", session.failure?.message() ?: "Prihlásenie už nie je platné.") {
                    TaxidoButton("Obnoviť prihlásenie", recover)
                    TaxidoButton("Prejsť na prihlásenie", forget, variant = TaxidoButtonVariant.TEXT)
                    SupportContact()
                }
                SessionStatus.ROTATION_UNCERTAIN -> CustomerSessionPanel("Prihlásenie treba obnoviť", "Obnovenie prihlásenia sa nepodarilo potvrdiť. Prihláste sa znova.") {
                    TaxidoButton("Prejsť na prihlásenie", forget)
                    SupportContact()
                }
                SessionStatus.LOGOUT_UNCONFIRMED -> CustomerSessionPanel("Odhlásenie nebolo potvrdené", "Zákaznícke údaje sú skryté. Zopakujte odhlásenie po obnovení pripojenia.") {
                    TaxidoButton("Zopakovať odhlásenie", logout)
                    TaxidoButton("Odhlásiť sa iba v tomto zariadení", forget, variant = TaxidoButtonVariant.TEXT)
                    SupportContact()
                }
                SessionStatus.ANONYMOUS -> account()
            }
            }
            // One pill outside the session branches: a same-epoch re-check disables it, lost access removes it at once.
            if (owned) {
                val shown = remember { arrayOf(CustomerDestination.HOME) }
                if (section != null) shown[0] = section
                AnimatedVisibility(showBar,Modifier.align(Alignment.BottomCenter),
                    enter=fadeIn(TaxidoMotionTokens.standardTween()),exit=fadeOut(tween(TaxidoMotionTokens.pressInMs))) {
                    // A landscape phone keeps its few lines for the content.
                    val gap = if (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480) 4.dp else 12.dp
                    Box(Modifier.padding(horizontal=20.dp,vertical=gap).onSizeChanged { barHeight=it.height }) {
                        CustomerBottomNavigation(shown[0],{ go(CustomerDestination.HOME) },{ go(CustomerDestination.ACTIVE_BOOKINGS) },
                            { go(CustomerDestination.ACCOUNT) },enabled=showBar && session.customerAccess())
                    }
                }
            }
        }
    }
}

/** Shown over the owner's screens while the app is outside the foreground, so a system preview has nothing to show. */
@Composable
private fun CustomerPrivacyCover() {
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background) {
        Box(Modifier.fillMaxSize().padding(TaxidoSpacing.lg), contentAlignment = Alignment.Center) { TaxidoWordmark(Modifier.width(128.dp)) }
    }
}

@Composable
fun CustomerSessionPanel(title: String, message: String, busy: Boolean = false, brand: Boolean = true,
    actions: @Composable ColumnScope.() -> Unit = {}) {
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background, contentColor = LocalTaxidoColors.current.foreground) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
            // The brand belongs to a fresh start; a check of a session already open must not look like one.
            if (brand) {
                TaxidoWordmark(Modifier.width(128.dp))
                Spacer(Modifier.height(TaxidoSpacing.xl))
            }
            TaxidoSurface(Modifier.fillMaxWidth()) {
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
                Spacer(Modifier.height(TaxidoSpacing.base))
                Text(message)
                if (busy) { Spacer(Modifier.height(TaxidoSpacing.lg)); CircularProgressIndicator(Modifier.semantics { contentDescription = "Prebieha bezpečné overenie" }) }
            }
            actions()
        }
    }
}
