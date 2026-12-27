package fyi.morsel.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Records which code cold starts and the Log screen use, so that ART compiles it when Morsel is installed. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val baselineProfileRule = BaselineProfileRule()

    @Before
    fun seed() = seedLog()

    @Test
    fun startup() = baselineProfileRule.collect(packageName = targetPackage, includeInStartupProfile = true) {
        openLog()
    }

    @Test
    fun logScreen() = baselineProfileRule.collect(packageName = targetPackage) {
        openLog()
        flingLog(times = 3)
        zoomTo("Week")
        flingLog(times = 2)
        zoomTo("Month")
        flingLog(times = 2)
        zoomTo("Day")
    }
}
