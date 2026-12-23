package eu.taxido.customer.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val TARGET = "eu.taxido.customer.debug"

/** Emulator figures show regressions only; the jank budget is judged on a physical phone. */
@RunWith(AndroidJUnit4::class)
class CustomerBenchmark {
    @get:Rule val benchmark = MacrobenchmarkRule()

    private fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .setClassName(TARGET, "eu.taxido.customer.app.MainActivity")

    @Test fun coldStart() = benchmark.measureRepeated(
        packageName = TARGET, metrics = listOf(StartupTimingMetric(), FrameTimingMetric()),
        compilationMode = CompilationMode.Partial(), startupMode = StartupMode.COLD, iterations = 5,
    ) { startActivityAndWait(launcher()) }

    /** Needs a signed-in session left on the device; it is skipped, not passed, without one. */
    @Test fun sectionsAndHistoryScroll() {
        // Asked before measuring: an iteration without frames is an error, not a skip.
        val screen = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        screen.executeShellCommand("am start -W -n $TARGET/eu.taxido.customer.app.MainActivity")
        assumeTrue("Sign in on the device first", screen.wait(Until.hasObject(By.text("Moje jazdy")), 10_000))
        benchmark.measureRepeated(
            packageName = TARGET, metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(), startupMode = StartupMode.WARM, iterations = 5,
            setupBlock = {
                startActivityAndWait(launcher())
                device.wait(Until.hasObject(By.text("Moje jazdy")), 10_000)
            },
        ) {
            device.findObject(By.text("Moje jazdy")).click()
            device.waitForIdle()
            device.findObject(By.scrollable(true))?.let { list ->
                list.setGestureMargin(device.displayWidth / 5)
                list.fling(Direction.DOWN)
                list.fling(Direction.UP)
            }
            device.findObject(By.text("Účet")).click()
            device.waitForIdle()
            device.findObject(By.text("Domov")).click()
            device.waitForIdle()
        }
    }
}
