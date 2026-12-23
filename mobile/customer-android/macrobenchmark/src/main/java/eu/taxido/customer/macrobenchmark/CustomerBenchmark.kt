package eu.taxido.customer.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

private const val TARGET = "eu.taxido.customer.debug"
private const val TIMEOUT = 10_000L

private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    .setClassName(TARGET, "eu.taxido.customer.app.MainActivity")

/** Every scenario needs a signed-in session left on the device; without one it is skipped, not passed. */
private fun assumeSignedIn() {
    val screen = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    screen.executeShellCommand("am start -W -n $TARGET/eu.taxido.customer.app.MainActivity")
    // Home content, not the pill: the process must not be killed while the session is still being rotated.
    assumeTrue("Sign in on the device first", screen.wait(Until.hasObject(By.text("Kam cestujete?")), TIMEOUT))
    screen.waitForIdle()
}

private fun UiDevice.open(label: String) {
    requireNotNull(wait(Until.findObject(By.text(label)), TIMEOUT)) { "Nothing labelled $label" }.click()
    waitForIdle()
}

private fun MacrobenchmarkScope.signedInHome() {
    startActivityAndWait(launcher())
    check(device.wait(Until.hasObject(By.text("Kam cestujete?")), TIMEOUT)) {
        "Signed-in Home did not appear: " + device.findObjects(By.pkg(TARGET)).mapNotNull { it.text }.take(8)
    }
}

private fun UiDevice.openRides() {
    open("Moje jazdy")
    check(wait(Until.hasObject(By.desc("Detail jazdy")), TIMEOUT)) { "The history needs at least one ride" }
}

private fun UiDevice.scrollRides() {
    val list = requireNotNull(findObject(By.scrollable(true)))
    list.setGestureMargin(displayWidth / 5)
    repeat(2) { list.fling(Direction.DOWN) }
    repeat(2) { list.fling(Direction.UP) }
    waitForIdle()
}

private fun UiDevice.visitSections() {
    openRides()
    open("Účet")
    open("Osobné údaje")
    pressBack()
    waitForIdle()
    open("Domov")
}

/** Writes the profiles to check in; run against the unminified build (-Ptaxido.profile=true). */
class CustomerBaselineProfile {
    @get:Rule val profile = BaselineProfileRule()

    @Test fun startup() {
        assumeSignedIn()
        profile.collect(packageName = TARGET, includeInStartupProfile = true) { pressHome(); signedInHome() }
    }

    @Test fun journeys() {
        assumeSignedIn()
        profile.collect(packageName = TARGET) {
            pressHome()
            signedInHome()
            device.openRides()
            device.scrollRides()
            device.visitSections()
        }
    }
}

/** Emulator figures show regressions only; the jank budget is judged on a physical phone. */
@RunWith(Parameterized::class)
@OptIn(androidx.benchmark.macro.ExperimentalMacrobenchmarkApi::class)
class CustomerBenchmark(private val profiled: Boolean) {
    @get:Rule val benchmark = MacrobenchmarkRule()

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "profiled={0}")
        fun modes() = listOf(arrayOf<Any>(false), arrayOf<Any>(true))
    }

    // Require fails the run when the APK carries no profile, so a "profiled" figure cannot be an unprofiled one.
    private val compilation: CompilationMode
        get() = when {
            // Below Android 14 resetting compilation reinstalls the app and loses the signed-in session. With
            // keepData the caller compiles it beforehand (cmd package compile) and nothing is touched here.
            InstrumentationRegistry.getArguments().getString("keepData") == "true" -> CompilationMode.Ignore()
            profiled -> CompilationMode.Partial(BaselineProfileMode.Require)
            else -> CompilationMode.None()
        }

    private val iterations get() = InstrumentationRegistry.getArguments().getString("taxido.iterations")?.toInt() ?: 10

    private fun startup(mode: StartupMode) {
        assumeSignedIn()
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation, startupMode = mode, iterations = iterations,
            setupBlock = { pressHome() },
        ) { signedInHome() }
    }

    @Test fun coldStart() = startup(StartupMode.COLD)
    @Test fun warmStart() = startup(StartupMode.WARM)
    @Test fun hotStart() = startup(StartupMode.HOT)

    @Test fun navigation() {
        assumeSignedIn()
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(FrameTimingMetric()),
            compilationMode = compilation, iterations = iterations,
            setupBlock = { killProcess(); signedInHome() },
        ) { device.visitSections() }
    }

    @Test fun historyScroll() {
        assumeSignedIn()
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(FrameTimingMetric()),
            compilationMode = compilation, iterations = iterations,
            setupBlock = { killProcess(); signedInHome(); device.openRides() },
        ) { device.scrollRides() }
    }
}
