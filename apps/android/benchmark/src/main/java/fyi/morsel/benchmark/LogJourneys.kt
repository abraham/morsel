package fyi.morsel.benchmark

import android.os.SystemClock
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.util.regex.Pattern

private const val SEED_TIMEOUT_MS = 300_000L
private const val UI_TIMEOUT_MS = 10_000L

// Few enough steps that lifting the finger leaves the list flinging.
private const val FLING_STEPS = 12

// UiAutomator considers the app idle while a list is still flinging, so waiting for idle cuts flings short.
private const val FLING_SETTLE_MS = 1_500L

private val SEED_FINISHED = Pattern.compile("Seeded|Seeding failed.*", Pattern.DOTALL)

/** Set by the Baseline Profile plugin to the application ID of the build under test. */
internal val targetPackage: String
    get() = checkNotNull(
        InstrumentationRegistry.getArguments().getString("androidx.benchmark.targetPackageName")
    ) { "Run benchmarks through Gradle" }

/** Fills the log with synthetic data once per install. */
internal fun seedLog() {
    val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    device.wakeUp()
    device.executeShellCommand("am start -W -n $targetPackage/fyi.morsel.benchmark.SeedLogActivity")
    val finished = device.wait(Until.findObject(By.text(SEED_FINISHED)), SEED_TIMEOUT_MS)
    check(finished?.text == "Seeded") { finished?.text ?: "Seeding timed out" }
    device.pressHome()
}

internal fun MacrobenchmarkScope.openLog() {
    pressHome()
    startActivityAndWait()
    awaitZoomLevel("Day")
}

internal fun MacrobenchmarkScope.awaitZoomLevel(level: String) {
    check(device.wait(Until.hasObject(By.desc("Calendar view: $level. Change view")), UI_TIMEOUT_MS)) {
        "The log did not show $level view"
    }
}

internal fun MacrobenchmarkScope.flingLog(times: Int) {
    // Along the date gutter, away from photo carousels and swipeable cards.
    val x = device.displayWidth / 12
    val bottom = device.displayHeight * 7 / 10
    val top = device.displayHeight * 3 / 10
    repeat(times) {
        device.swipe(x, bottom, x, top, FLING_STEPS)
        SystemClock.sleep(FLING_SETTLE_MS)
    }
}

internal fun MacrobenchmarkScope.zoomTo(level: String) {
    device.findObject(By.descStartsWith("Calendar view: ")).click()
    device.wait(Until.findObject(By.text(level)), UI_TIMEOUT_MS).click()
    awaitZoomLevel(level)
    device.waitForIdle()
}
