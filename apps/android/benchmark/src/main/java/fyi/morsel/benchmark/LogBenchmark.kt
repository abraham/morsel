package fyi.morsel.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Measures the Log screen with three years of synthetic meals. See CONTRIBUTING.md for how to run it. */
@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
class LogBenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @Before
    fun seed() = seedLog()

    /** What someone gets right after installing without a Baseline Profile. */
    @Test
    fun coldStartWithoutProfile() = measureColdStart(CompilationMode.None())

    @Test
    fun coldStart() = measureColdStart(CompilationMode.Partial(BaselineProfileMode.Require))

    @Test
    fun flingDays() = measureInteraction { flingLog(times = 8) }

    @Test
    fun changeZoomLevel() = measureInteraction {
        zoomTo("Week")
        zoomTo("Month")
        zoomTo("Day")
    }

    /** `timeToFullDisplayMs` is when meals are visible; the initial display is only the loading screen. */
    private fun measureColdStart(compilationMode: CompilationMode) = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(StartupTimingMetric()),
        compilationMode = compilationMode,
        startupMode = StartupMode.COLD,
        iterations = 10,
        setupBlock = { pressHome() }
    ) {
        startActivityAndWait()
        awaitZoomLevel("Day")
    }

    private fun measureInteraction(interaction: MacrobenchmarkScope.() -> Unit) = benchmarkRule.measureRepeated(
        packageName = targetPackage,
        metrics = listOf(FrameTimingMetric(), CpuTimeMetric()),
        compilationMode = CompilationMode.Partial(BaselineProfileMode.Require),
        iterations = 10,
        setupBlock = {
            killProcess()
            openLog()
            device.waitForIdle()
        },
        measureBlock = interaction
    )
}
