package fyi.morsel.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.Metric.CaptureInfo
import androidx.benchmark.macro.Metric.Measurement
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor

/**
 * CPU time the app spent on its main thread and on coroutine worker threads, where the log is projected.
 * Frame times miss work that runs in the background, and vary more on emulators.
 */
@OptIn(ExperimentalMetricApi::class)
internal class CpuTimeMetric : TraceMetric() {
    override fun getMeasurements(captureInfo: CaptureInfo, traceSession: TraceProcessor.Session): List<Measurement> {
        val row = traceSession.query(
            """
            SELECT
                IFNULL(SUM(CASE WHEN thread.is_main_thread THEN sched.dur END), 0) / 1e6 AS main,
                IFNULL(SUM(CASE WHEN thread.name GLOB 'DefaultDispatch*' THEN sched.dur END), 0) / 1e6 AS workers
            FROM sched
            JOIN thread USING (utid)
            JOIN process USING (upid)
            WHERE process.name = '${captureInfo.targetPackageName}' AND sched.dur > 0
            """.trimIndent()
        ).single()
        return listOf(
            Measurement("cpuMainMs", row.double("main")),
            Measurement("cpuWorkersMs", row.double("workers"))
        )
    }
}
