package eu.taxido.customer.app

import androidx.activity.compose.BackHandler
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
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import eu.taxido.customer.core.maps.CustomerHomeMapState
import eu.taxido.customer.core.maps.LocalCustomerHomeMapState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.ui.message
import eu.taxido.customer.core.ui.design.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomerAppShell(
    session: SessionState, navigation: CustomerNavigation, shell: CustomerShellViewModel,
    logout: () -> Unit, recover: () -> Unit, forget: () -> Unit,
    home: @Composable () -> Unit, route: @Composable () -> Unit,
    profile: @Composable () -> Unit, account: @Composable () -> Unit, booking: @Composable () -> Unit = {}, rides: @Composable () -> Unit = {},
    accountRoot: @Composable () -> Unit = profile, extra: @Composable (CustomerDestination) -> Unit = {},
    revalidate: () -> Unit = recover,
) {
    val visibleNavigation = if (shell.matches(session)) navigation else CustomerNavigation()
    // Immediate render gate uses the current session, never the previous navigation permission.
    SideEffect { shell.session(session) }
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()) {
            when (session.status) {
                SessionStatus.BOOTSTRAPPING, SessionStatus.REFRESHING -> CustomerSessionPanel("Overujeme prihlásenie", "Bezpečne overujeme reláciu…", busy = true)
                SessionStatus.REVALIDATING -> CustomerSessionPanel("Obnovujeme pripojenie", when (navigation.destination) {
                    CustomerDestination.BOOKING_DETAIL -> "Overujeme aktuálny stav jazdy."
                    CustomerDestination.BOOKING_CONFIRMATION -> "Overujeme výsledok platby."
                    else -> "Bezpečne overujeme reláciu…"
                }, busy = true)
                SessionStatus.UNAVAILABLE -> CustomerSessionPanel(
                    when (session.failure) {
                        eu.taxido.customer.core.network.Failure.NETWORK -> "Bez internetového pripojenia"
                        else -> "Server je dočasne nedostupný"
                    }, "Po obnovení pripojenia overíme reláciu a nadviažeme tam, kde ste skončili.",
                ) {
                    TaxidoButton("Skúsiť znova", revalidate)
                    TaxidoButton("Odhlásiť sa", logout, variant = TaxidoButtonVariant.TEXT)
                }
                SessionStatus.LOGGING_OUT -> CustomerSessionPanel("Odhlasujeme vás", "Bezpečne ukončujeme reláciu…", busy = true)
                SessionStatus.AUTHENTICATED -> if (session.customerAccess()) key(session.epoch) {
                    BackHandler(visibleNavigation.destination != CustomerDestination.HOME) { shell.back() }
                    val holder = rememberSaveableStateHolder()
                    val homeMap = remember { CustomerHomeMapState() }
                    val density = LocalDensity.current
                    var barHeight by remember { mutableStateOf(80.dp) }
                    val showBar = visibleNavigation.destination.isMainSection() && !WindowInsets.isImeVisible
                    val direction = if(LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
                    val swipe = remember { mutableFloatStateOf(0f) }
                    val threshold = with(density) { 56.dp.toPx() }
                    val swipeEnabled = visibleNavigation.destination.isMainSection() && !WindowInsets.isImeVisible
                    val sectionGesture = if(swipeEnabled) Modifier.pointerInput(visibleNavigation.destination,direction) {
                        detectHorizontalDragGestures(
                            onDragStart={ swipe.floatValue=0f },
                            onHorizontalDrag={ change,amount -> change.consume();swipe.floatValue+=amount },
                            onDragCancel={ swipe.floatValue=0f },
                            onDragEnd={
                                val index=when(visibleNavigation.destination) { CustomerDestination.HOME -> 0;CustomerDestination.ACCOUNT -> 2;else -> 1 }
                                val amount=swipe.floatValue*direction
                                swipe.floatValue=0f
                                val target=if(amount < -threshold)index+1 else if(amount > threshold)index-1 else index
                                if(target != index) when(target) {
                                    0 -> shell.open(CustomerDestination.HOME)
                                    1 -> shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE)
                                    2 -> shell.open(CustomerDestination.ACCOUNT)
                                }
                            })
                    } else Modifier
                    val contentAlpha = remember { Animatable(1f) }
                    LaunchedEffect(visibleNavigation.destination) {
                        // Never animate the native map or overlapping copies of a destination.
                        if (visibleNavigation.destination.isMainSection() && visibleNavigation.destination != CustomerDestination.HOME) {
                            contentAlpha.snapTo(.65f); contentAlpha.animateTo(1f,tween(150))
                        } else contentAlpha.snapTo(1f)
                    }
                    Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxSize().padding(bottom=if(showBar)barHeight+24.dp else 0.dp)
                        .testTag("customer-section-content").then(sectionGesture)
                        .graphicsLayer { translationX=(swipe.floatValue*.12f).coerceIn(-threshold*.6f,threshold*.6f);alpha=if(visibleNavigation.destination == CustomerDestination.HOME || !visibleNavigation.destination.isMainSection())1f else contentAlpha.value }) {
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
                    if (showBar) Box(Modifier.align(Alignment.BottomCenter).padding(horizontal=20.dp,vertical=12.dp)
                        .onSizeChanged { barHeight=with(density){it.height.toDp()}-24.dp }) {
                        CustomerBottomNavigation(visibleNavigation.destination,
                            { shell.open(CustomerDestination.HOME) }, { shell.rides(eu.taxido.customer.core.network.BookingScope.ACTIVE) },
                            { shell.open(CustomerDestination.ACCOUNT) })
                    }
                    }
                } else CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                SessionStatus.ROLE_DENIED -> CustomerSessionPanel("Zákaznícky účet nie je dostupný", "Tento účet nemá zákaznícky prístup. Prihláste sa zákazníckym účtom.") { TaxidoButton("Odhlásiť sa", logout) }
                SessionStatus.SESSION_EXPIRED -> CustomerSessionPanel("Reláciu treba obnoviť", session.failure?.message() ?: "Prihlásenie už nie je platné.") {
                    TaxidoButton("Obnoviť reláciu", recover)
                    TaxidoButton("Prejsť na prihlásenie", forget, variant = TaxidoButtonVariant.TEXT)
                }
                SessionStatus.ROTATION_UNCERTAIN -> CustomerSessionPanel("Reláciu treba obnoviť", "Obnovenie relácie sa nepodarilo potvrdiť. Prihláste sa znova.") {
                    TaxidoButton("Prejsť na prihlásenie", forget)
                }
                SessionStatus.LOGOUT_UNCONFIRMED -> CustomerSessionPanel("Odhlásenie nebolo potvrdené", "Zákaznícke údaje sú skryté. Zopakujte odhlásenie po obnovení pripojenia.") {
                    TaxidoButton("Zopakovať odhlásenie", logout)
                    TaxidoButton("Vymazať iba lokálnu reláciu", forget, variant = TaxidoButtonVariant.TEXT)
                }
                SessionStatus.ANONYMOUS -> account()
            }
        }
    }
}

@Composable
fun CustomerSessionPanel(title: String, message: String, busy: Boolean = false, actions: @Composable ColumnScope.() -> Unit = {}) {
    Surface(Modifier.fillMaxSize(), color = LocalTaxidoColors.current.background, contentColor = LocalTaxidoColors.current.foreground) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding()
            .verticalScroll(rememberScrollState()).padding(TaxidoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(TaxidoSpacing.lg)) {
            Text("TAXIDO", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(TaxidoSpacing.xl))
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
