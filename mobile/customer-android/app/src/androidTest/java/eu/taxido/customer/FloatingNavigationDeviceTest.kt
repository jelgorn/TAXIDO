package eu.taxido.customer

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import eu.taxido.customer.app.*
import eu.taxido.customer.core.auth.*
import eu.taxido.customer.core.model.*
import eu.taxido.customer.core.ui.design.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Real shell/indicator, synthetic content only; no provider or authentication substitution proof. */
class FloatingNavigationDeviceTest {
    @get:Rule val compose=createComposeRule()
    private val shell=CustomerShellViewModel()
    private val session=mutableStateOf(SessionState(SessionStatus.AUTHENTICATED,
        Identity(java.util.UUID.randomUUID(),"synthetic@example.test",setOf(Role.CUSTOMER)),1))
    private val showInput=mutableStateOf(false)
    private lateinit var view: android.view.View
    private var mapState: eu.taxido.customer.core.maps.CustomerHomeMapState?=null
    private val font=mutableFloatStateOf(1f)
    private val dark=mutableStateOf(false)
    private fun open() { compose.setContent {
        view=androidx.compose.ui.platform.LocalView.current
        DisposableEffect(Unit) {
            val activity=generateSequence(view.context) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>().first()
            val original=activity.window.attributes.softInputMode
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(activity.window,false)
            activity.window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            onDispose { activity.window.setSoftInputMode(original) }
        }
        val d=LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density,font.floatValue)) { TaxidoDesignTheme(dark.value) {
            val nav by shell.navigation.collectAsState()
            CustomerAppShell(session.value,nav,shell,{},{},{},
                home={
                    val retained=eu.taxido.customer.core.maps.LocalCustomerHomeMapState.current
                    SideEffect { if(mapState==null) mapState=retained else assertSame(mapState,retained) }
                    Column(Modifier.fillMaxSize().background(LocalTaxidoColors.current.surfaceAlt).verticalScroll(rememberScrollState()).padding(24.dp)) {
                    Text("TAXIDO",style=TaxidoType.price);Spacer(Modifier.height(24.dp))
                    Text("Vaša cesta začína tu",style=TaxidoType.stepHeading)
                    Text("Syntetický obsah bez načítania mapy",color=LocalTaxidoColors.current.mutedForeground)
                    var count by rememberSaveable { mutableIntStateOf(0) }
                    TextButton({count++}) { Text("Počet $count") }
                    if(showInput.value) { var input by remember { mutableStateOf("") };TaxidoTextField(input,{input=it},"Testovací vstup") }
                    Spacer(Modifier.height(500.dp));Text("Posledný prvok")
                } },route={Text("Vnorená obrazovka")},profile={},account={Text("Prihlásenie")},
                rides={TaxidoFormLayout("Vaše jazdy", "Prehľad jázd") { Text("Zatiaľ nemáte žiadne jazdy") }},
                accountRoot={TaxidoFormLayout("Váš účet", "Osobné údaje a nastavenia") {
                    Text("Syntetický zákazník")
                    var clicks by rememberSaveable { mutableIntStateOf(0) }
                    TextButton({clicks++}) { Text("Klik $clicks") }
                }})
        } }
    } }
    private fun tab(label:String)=compose.onNode(hasText(label) and isSelectable())
    private fun capture(name:String) {
        if(InstrumentationRegistry.getArguments().getString("pillCapture")!="true")return
        compose.waitForIdle()
        java.io.File(InstrumentationRegistry.getInstrumentation().targetContext.noBackupFilesDir,"cust-ux03-$name.png").outputStream().use {
            compose.onRoot().captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
        }
        Thread.sleep(800)
    }
    @Test fun selectionStateBackInsetsAndCaptures() {
        open();tab("Domov").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Počet 0").performClick()
        capture("home")
        tab("Moje jazdy").performClick().assertIsSelected();capture("rides")
        tab("Účet").performClick().assertIsSelected();capture("account")
        Espresso.pressBack();tab("Domov").assertIsSelected()
        compose.onNodeWithText("Počet 1").assertExists()
        compose.onNodeWithText("Posledný prvok").performScrollTo().assertIsDisplayed()
        tab("Účet").performClick();Espresso.pressBack()
        compose.onNodeWithText("Posledný prvok").assertIsDisplayed()
        repeat(12) { tab(if(it%2==0)"Účet" else "Moje jazdy").performClick() }
        tab("Moje jazdy").assertIsSelected()
        compose.runOnIdle { shell.open(CustomerDestination.ROUTE) }
        compose.onAllNodes(isSelectable()).assertCountEquals(0)
        compose.runOnIdle { session.value=SessionState(SessionStatus.ANONYMOUS,epoch=2) }
        compose.onNodeWithText("Prihlásenie").assertExists();compose.onAllNodes(isSelectable()).assertCountEquals(0)
    }
    @Test fun pillPolicyCoversEveryDestination() {
        val rides=CustomerDestination.ACTIVE_BOOKINGS
        val history=eu.taxido.customer.core.network.BookingScope.HISTORY
        val expected=mapOf(CustomerDestination.HOME to CustomerDestination.HOME,CustomerDestination.ACTIVE_BOOKINGS to rides,
            CustomerDestination.BOOKING_HISTORY to rides,CustomerDestination.ACCOUNT to CustomerDestination.ACCOUNT,
            CustomerDestination.PROFILE to CustomerDestination.ACCOUNT,CustomerDestination.SETTINGS to CustomerDestination.ACCOUNT,
            CustomerDestination.SUPPORT to CustomerDestination.ACCOUNT,CustomerDestination.NOTIFICATIONS to CustomerDestination.HOME,
            CustomerDestination.ROUTE to null,CustomerDestination.BOOKING_CONFIRMATION to null,CustomerDestination.BOOKING_DETAIL to null)
        for(destination in CustomerDestination.entries) {
            assertTrue("$destination",destination in expected)
            assertEquals("$destination",expected[destination],CustomerNavigation(destination).section())
        }
        assertEquals(rides,CustomerNavigation(CustomerDestination.BOOKING_DETAIL,bookingScope=history).section())
        assertEquals(CustomerDestination.ACCOUNT,CustomerNavigation(CustomerDestination.NOTIFICATIONS,notificationReturn=CustomerDestination.ACCOUNT).section())
        assertNull(CustomerNavigation(CustomerDestination.SUPPORT,supportFromRide=true).section())
        assertEquals(rides,CustomerNavigation(CustomerDestination.SUPPORT,bookingScope=history,supportFromRide=true).section())
    }
    @Test fun pillStaysOnSubsectionsAndReturnsAfterWorkflow() {
        open()
        for(page in listOf(CustomerDestination.PROFILE,CustomerDestination.SETTINGS,CustomerDestination.SUPPORT)) {
            compose.runOnIdle { shell.open(page) };tab("Účet").assertIsDisplayed().assertIsSelected()
        }
        for(page in listOf(CustomerDestination.ROUTE,CustomerDestination.BOOKING_CONFIRMATION)) {
            compose.runOnIdle { shell.open(page) };compose.onAllNodes(isSelectable()).assertCountEquals(0)
            compose.runOnIdle { shell.open(CustomerDestination.HOME) };tab("Domov").assertIsDisplayed().assertIsSelected().assertIsEnabled()
        }
    }
    @Test fun revalidationKeepsInertPillWithoutContentForTheSameEpoch() {
        open();tab("Účet").performClick();compose.onNodeWithText("Klik 0").performClick()
        val signedIn=session.value
        fun switch(value:SessionState) {
            compose.mainClock.autoAdvance=false
            compose.runOnIdle { session.value=value }
            repeat(12) { compose.mainClock.advanceTimeByFrame();tab("Účet").assertIsDisplayed().assertIsSelected() }
            compose.mainClock.autoAdvance=true
        }
        for(status in listOf(SessionStatus.REVALIDATING,SessionStatus.REFRESHING,SessionStatus.UNAVAILABLE)) {
            switch(SessionState(status,epoch=signedIn.epoch))
            tab("Účet").assertIsNotEnabled()
            compose.onNodeWithText("Klik 1").assertDoesNotExist()
            tab("Domov").performTouchInput { down(center);up() }
            switch(signedIn)
            tab("Účet").assertIsEnabled();compose.onNodeWithText("Klik 1").assertIsDisplayed()
        }
        for(state in listOf(SessionState(SessionStatus.REVALIDATING,epoch=2),SessionState(SessionStatus.SESSION_EXPIRED,epoch=2),
            SessionState(SessionStatus.LOGGING_OUT,epoch=2))) {
            // A new epoch must not inherit the previous map camera; within one epoch the host asserts it is retained.
            val changed=session.value.epoch!=signedIn.epoch
            val previous=compose.runOnIdle { mapState.also { mapState=null;session.value=signedIn } }
            tab("Domov").performClick()
            compose.runOnIdle { assertNotNull(mapState);assertEquals(changed,previous!==mapState) }
            compose.runOnIdle { session.value=state };compose.onAllNodes(isSelectable()).assertCountEquals(0)
        }
    }
    @Test fun keyboardHidesPillAndRestoresItAfterDismissal() {
        open();compose.runOnIdle { showInput.value=true }
        compose.onNode(hasSetTextAction()).performScrollTo().performClick()
        compose.waitUntil(5000) { androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==true }
        compose.onAllNodes(isSelectable()).assertCountEquals(0)
        Espresso.pressBack()
        compose.waitUntil(5000) { androidx.core.view.ViewCompat.getRootWindowInsets(view)?.isVisible(androidx.core.view.WindowInsetsCompat.Type.ime())==false }
        tab("Domov").assertIsDisplayed().assertIsSelected()
    }
    @Test fun capsuleScrubbingAndContentSwipesPreserveState() {
        open();compose.onNodeWithText("Počet 0").performClick();capture("home")
        val bar=compose.onNodeWithTag("customer-navigation")
        val indicator=compose.onNodeWithTag("customer-navigation-indicator",useUnmergedTree=true)
        val initial=indicator.fetchSemanticsNode().boundsInRoot.left
        val recording=InstrumentationRegistry.getArguments().getString("pillCapture")=="true"
        bar.performTouchInput { down(androidx.compose.ui.geometry.Offset(width/6f,height/2f)) }
        val steps=if(recording)8 else 1
        for(step in 1..steps) {
            val fraction=1f/6f+(.34f-1f/6f)*step/steps
            bar.performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(width*fraction,height/2f)) }
            if(recording)Thread.sleep(35)
        }
        compose.waitForIdle()
        assertTrue(indicator.fetchSemanticsNode().boundsInRoot.left>initial)
        tab("Domov").assertIsSelected()
        for(step in 1..steps) {
            val fraction=.34f+(.5f-.34f)*step/steps
            bar.performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(width*fraction,height/2f)) }
            if(recording)Thread.sleep(35)
        }
        bar.performTouchInput { up() }
        tab("Moje jazdy").assertIsSelected();capture("rides")
        val content=compose.onNodeWithTag("customer-section-content")
        if(recording) {
            content.performTouchInput { down(androidx.compose.ui.geometry.Offset(width*.8f,height*.5f)) }
            for(step in 1..12) {
                content.performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(width*(.8f-.6f*step/12),height*.5f)) }
                Thread.sleep(25)
            }
            content.performTouchInput { up() }
        } else content.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width*.8f,height*.5f),androidx.compose.ui.geometry.Offset(width*.2f,height*.5f),300) }
        tab("Účet").assertIsSelected();capture("account")
        content.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width*.8f,height*.5f),androidx.compose.ui.geometry.Offset(width*.2f,height*.5f),300) };tab("Účet").assertIsSelected()
        content.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width*.2f,height*.5f),androidx.compose.ui.geometry.Offset(width*.8f,height*.5f),300) };tab("Moje jazdy").assertIsSelected()
        content.performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width*.2f,height*.5f),androidx.compose.ui.geometry.Offset(width*.8f,height*.5f),300) };tab("Domov").assertIsSelected()
        compose.onNodeWithText("Počet 1").assertExists()
        bar.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(width/6f,height/2f))
            moveTo(androidx.compose.ui.geometry.Offset(width*.7f,height/2f));cancel()
        }
        tab("Domov").assertIsSelected()
        content.performTouchInput { swipeUp() };tab("Domov").assertIsSelected()
    }
    @Test fun singleIndicatorSlidesAndRetargetsDuringMotion() {
        val destination=mutableStateOf(CustomerDestination.HOME)
        compose.setContent { TaxidoDesignTheme { CustomerBottomNavigation(destination.value,{},{},{}) } }
        val indicator=compose.onNodeWithTag("customer-navigation-indicator",useUnmergedTree=true)
        val initial=indicator.fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance=false
        compose.runOnIdle { destination.value=CustomerDestination.ACCOUNT }
        compose.mainClock.advanceTimeBy(80)
        val middle=indicator.fetchSemanticsNode().boundsInRoot
        assertTrue(middle.left>initial.left);assertTrue(middle.left<initial.left+initial.width*2)
        repeat(12) { index ->
            compose.runOnIdle { destination.value=if(index%2==0)CustomerDestination.ACTIVE_BOOKINGS else CustomerDestination.HOME }
            compose.mainClock.advanceTimeBy(16)
        }
        compose.mainClock.advanceTimeBy(1500)
        compose.onAllNodesWithTag("customer-navigation-indicator",useUnmergedTree=true).assertCountEquals(1)
        assertEquals(initial.left,indicator.fetchSemanticsNode().boundsInRoot.left,1f)
        tab("Domov").assertIsSelected()
        compose.mainClock.autoAdvance=true
    }
    @Test fun sameDirectionRetargetKeepsMomentum() {
        val destination=mutableStateOf(CustomerDestination.HOME)
        compose.setContent { TaxidoDesignTheme { CustomerBottomNavigation(destination.value,{},{},{}) } }
        val indicator=compose.onNodeWithTag("customer-navigation-indicator",useUnmergedTree=true)
        compose.mainClock.autoAdvance=false
        compose.runOnIdle { destination.value=CustomerDestination.ACTIVE_BOOKINGS }
        compose.mainClock.advanceTimeBy(64)
        val a=indicator.fetchSemanticsNode().boundsInRoot.center.x
        compose.mainClock.advanceTimeBy(16)
        val b=indicator.fetchSemanticsNode().boundsInRoot.center.x
        compose.runOnIdle { destination.value=CustomerDestination.ACCOUNT }
        compose.mainClock.advanceTimeBy(32)
        val c=indicator.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue("Moving before retarget",b>a)
        assertTrue("Retarget must retain momentum: before=${(b-a)/16}, after=${(c-b)/32}", (c-b)/32>(b-a)/16*.65f)
        compose.mainClock.autoAdvance=true
    }
    @Test fun labelsAndPanelNeverResizeDuringSelection() {
        val destination=mutableStateOf(CustomerDestination.HOME)
        compose.setContent {
            val density=LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density,2f)) {
                TaxidoDesignTheme { CustomerBottomNavigation(destination.value,{},{},{}) }
            }
        }
        val bar=compose.onNodeWithTag("customer-navigation")
        val label=compose.onNodeWithTag("navigation-label-Moje jazdy",useUnmergedTree=true)
        val bounds=bar.fetchSemanticsNode().boundsInRoot
        val textBounds=label.fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance=false
        compose.runOnIdle { destination.value=CustomerDestination.ACTIVE_BOOKINGS }
        repeat(20) {
            compose.mainClock.advanceTimeBy(16)
            assertEquals(bounds,bar.fetchSemanticsNode().boundsInRoot)
            assertEquals(textBounds,label.fetchSemanticsNode().boundsInRoot)
        }
        tab("Moje jazdy").performClick().assertIsSelected()
        compose.mainClock.advanceTimeBy(320)
        assertEquals(bounds,bar.fetchSemanticsNode().boundsInRoot)
        compose.mainClock.autoAdvance=true
    }
    @Test fun motionSequenceAtWallClockSpeed() {
        open();compose.waitForIdle()
        val recording=InstrumentationRegistry.getArguments().getString("motionVideo")=="true"
        compose.mainClock.autoAdvance=false
        fun pace(ms: Long) {
            if(!recording) { compose.mainClock.advanceTimeBy(ms);return }
            val wall=android.os.SystemClock.elapsedRealtime()
            val clock=compose.mainClock.currentTime
            while(android.os.SystemClock.elapsedRealtime()-wall<ms) {
                val target=clock+(android.os.SystemClock.elapsedRealtime()-wall).coerceAtMost(ms)
                val delta=target-compose.mainClock.currentTime
                if(delta>0)compose.mainClock.advanceTimeBy(delta,ignoreFrameDuration=true)
                Thread.sleep(8)
            }
            val remaining=clock+ms-compose.mainClock.currentTime
            if(remaining>0)compose.mainClock.advanceTimeBy(remaining,ignoreFrameDuration=true)
        }
        fun touch(label:String,hold:Long=70,after:Long=420) {
            tab(label).performTouchInput { down(center) };pace(hold)
            tab(label).performTouchInput { up() };pace(after)
            tab(label).assertIsSelected()
        }
        pace(600)
        touch("Moje jazdy");pace(300)
        touch("Účet");pace(300)
        touch("Domov");pace(300)
        touch("Moje jazdy",30,80);touch("Účet",30,80);touch("Domov",30,420)
        touch("Účet");touch("Moje jazdy",30,80);touch("Domov",30,420)
        val indicator=compose.onNodeWithTag("customer-navigation-indicator",useUnmergedTree=true)
        val resting=indicator.fetchSemanticsNode().boundsInRoot.center.x
        touch("Domov")
        assertEquals(resting,indicator.fetchSemanticsNode().boundsInRoot.center.x,1f)
        touch("Účet");Espresso.pressBack();pace(420);tab("Domov").assertIsSelected()
        pace(600);compose.mainClock.autoAdvance=true
    }
    @Test fun largerFontsThemesAndTouchTargets() {
        open()
        for(isDark in listOf(false,true))for(scale in listOf(1f,2f)) {
            compose.runOnIdle { dark.value=isDark;font.floatValue=scale }
            for(label in listOf("Domov","Moje jazdy","Účet"))tab(label).assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick().assertIsSelected()
        }
    }
}
