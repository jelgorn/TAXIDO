package eu.taxido.mobile.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

internal const val TARGET = "eu.taxido.mobile.debug"

internal fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    .setClassName(TARGET, "eu.taxido.mobile.app.MainActivity")

/** The signed-in home with the state the server confirmed, the same moment the app reports as fully drawn. */
internal fun UiDevice.awaitHome() = wait(Until.hasObject(By.text(Pattern.compile("Ste (offline|online)"))), 15_000)

internal fun MacrobenchmarkScope.open(section: String) {
    device.wait(Until.hasObject(By.text(section)), 10_000)
    device.findObject(By.text(section)).click()
    device.waitForIdle()
}

internal fun MacrobenchmarkScope.scroll() {
    device.findObject(By.scrollable(true))?.let { list ->
        list.setGestureMargin(device.displayWidth / 5)
        list.fling(Direction.DOWN)
        list.fling(Direction.UP)
    }
    device.waitForIdle()
}

private fun argument(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

/**
 * A process killed while it renews its session is signed out by design, and the benchmark library kills it at will.
 * The arguments taxido.email and taxido.password (a synthetic account only) let a run sign in again outside a measurement.
 */
private fun UiDevice.signInAgain() {
    val email = argument("taxido.email") ?: return
    if (!wait(Until.hasObject(By.text("Heslo")), 5_000)) {
        // The session-expired screen comes before the form.
        findObject(By.text("Prihlásiť sa"))?.click()
        if (!wait(Until.hasObject(By.text("Heslo")), 5_000)) return
    }
    val fields = findObjects(By.clazz("android.widget.EditText"))
    fields[0].text = email
    fields[1].text = requireNotNull(argument("taxido.password"))
    pressKeyCode(android.view.KeyEvent.KEYCODE_ESCAPE)
    wait(Until.findObject(By.text("Prihlásiť sa")), 5_000)?.click()
}

/** Needs a signed-in session left on the device (or the arguments above); it is skipped, not passed, without one. */
internal fun requireSignedIn() {
    val screen = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    screen.executeShellCommand("am start -W -n $TARGET/eu.taxido.mobile.app.MainActivity")
    if (!screen.wait(Until.hasObject(By.text("História")), 10_000)) screen.signInAgain()
    assumeTrue("Sign in on the device first", screen.wait(Until.hasObject(By.text("História")), 15_000))
}

/** Unmeasured preparation: leaves a signed-in home behind, or fails the run instead of measuring the login screen. */
internal fun MacrobenchmarkScope.signedInHome() {
    startActivityAndWait(launcher())
    if (!device.wait(Until.hasObject(By.text("História")), 5_000)) device.signInAgain()
    // A still running activity keeps the section of the previous iteration.
    device.wait(Until.findObject(By.text("Jazdiť")), 10_000)?.click()
    check(device.awaitHome()) {
        "The signed-in home was not reached: " + device.findObjects(By.pkg(TARGET).clazz("android.widget.TextView")).joinToString { it.text.orEmpty() }
    }
    device.waitForIdle()
}

/** The measured launch; it must end on the signed-in home. */
internal fun MacrobenchmarkScope.launchHome() {
    startActivityAndWait(launcher())
    check(device.awaitHome()) { "The signed-in home was not reached" }
}

private val withoutProfile = CompilationMode.None()
/** Exactly what an install from the store gets: the profile packaged in the APK. */
private val withProfile = CompilationMode.Partial(BaselineProfileMode.Require)

/** Emulator figures show regressions only; the jank budget is judged on a physical phone. */
@RunWith(AndroidJUnit4::class)
class DriverBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    private fun startup(mode: StartupMode, compilation: CompilationMode) {
        requireSignedIn()
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation, startupMode = mode, iterations = 10,
            setupBlock = {
                signedInHome()
                pressHome()
            },
        ) { launchHome() }
    }

    @Test fun coldStartWithoutProfile() = startup(StartupMode.COLD, withoutProfile)
    @Test fun coldStartWithProfile() = startup(StartupMode.COLD, withProfile)
    @Test fun warmStartWithoutProfile() = startup(StartupMode.WARM, withoutProfile)
    @Test fun warmStartWithProfile() = startup(StartupMode.WARM, withProfile)
    @Test fun hotStartWithoutProfile() = startup(StartupMode.HOT, withoutProfile)
    @Test fun hotStartWithProfile() = startup(StartupMode.HOT, withProfile)

    private fun frames(compilation: CompilationMode, before: MacrobenchmarkScope.() -> Unit,
        measured: MacrobenchmarkScope.() -> Unit) {
        // Asked before measuring: an iteration without frames is an error, not a skip.
        requireSignedIn()
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(FrameTimingMetric()),
            compilationMode = compilation, startupMode = StartupMode.WARM, iterations = 5,
            setupBlock = {
                signedInHome()
                before()
            },
            measureBlock = measured,
        )
    }

    private fun sections(compilation: CompilationMode) = frames(compilation, {}) {
        open("História")
        open("Zárobky")
        open("Účet")
        open("Jazdiť")
    }

    /** Needs more finished rides on the synthetic account than fit on one screen. */
    private fun history(compilation: CompilationMode) = frames(compilation, {
        open("História")
        device.wait(Until.hasObject(By.text("Jazda dokončená")), 10_000)
    }) { scroll() }

    /** The earnings page may fit on one screen, so its period filter is measured together with the scroll. */
    private fun earnings(compilation: CompilationMode) = frames(compilation, { open("Zárobky") }) {
        open("Týždeň")
        open("Mesiac")
        scroll()
        open("Dnes")
    }

    @Test fun sectionsWithoutProfile() = sections(withoutProfile)
    @Test fun sectionsWithProfile() = sections(withProfile)
    @Test fun historyScrollWithoutProfile() = history(withoutProfile)
    @Test fun historyScrollWithProfile() = history(withProfile)
    @Test fun earningsScrollWithoutProfile() = earnings(withoutProfile)
    @Test fun earningsScrollWithProfile() = earnings(withProfile)
}
