package fyi.morsel.data.ai

import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.ParseConfidence
import fyi.morsel.data.PlannedEntryItemDraft
import fyi.morsel.data.PlannedScheduleSpec
import java.io.File
import java.security.MessageDigest
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class MealPlanAiParserTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val now = LocalDateTime.of(2026, 11, 22, 8, 15)
    private val today = now.toLocalDate()

    @Test
    fun systemInstruction_passesOnlyCurrentDateWeekdayAndTime() = runTest {
        val prompt = MealPlanAiPrompt.systemInstruction(TestAiPromptStore.bundled(), now)
        assertTrue(prompt.contains("2026-11-22"))
        assertTrue(prompt.contains("SUNDAY"))
        assertTrue(prompt.contains("08:15"))
    }

    @Test
    fun responseParser_parsesSpanWeekdaysSingleDayAndClampsLimits() {
        val spanResult = MealPlanAiResponseParser.parse(
            rawOutput = """
                ```json
                {
                  "description": "Granola and greek yogurt",
                  "slot": "BREAKFAST",
                  "time": "08:30",
                  "mode": "SPAN",
                  "startDate": "2026-11-23",
                  "dayCount": 45,
                  "weekdays": null,
                  "weekCount": null
                }
                ```
            """.trimIndent(),
            today = today
        ) as MealPlanAiParseResult.Success

        assertEquals(ParseConfidence.HIGH, spanResult.draft.confidence)
        assertEquals(
            listOf(PlannedEntryItemDraft(ItemType.FOOD, "Granola and greek yogurt")),
            spanResult.draft.items
        )
        assertEquals(EntrySlot.BREAKFAST, spanResult.draft.slot)
        assertEquals(LocalTime.of(8, 30), spanResult.draft.plannedTime)
        assertEquals(
            PlannedScheduleSpec.Span(startDate = LocalDate.of(2026, 11, 23), dayCount = 30),
            spanResult.draft.schedule
        )

        val weekdaysResult = MealPlanAiResponseParser.parse(
            rawOutput = """
                {
                  "description": "Chicken salad",
                  "slot": "LUNCH",
                  "time": null,
                  "mode": "WEEKDAYS",
                  "startDate": "2026-11-22",
                  "dayCount": null,
                  "weekdays": ["Mon", "Wednesday", "FRI"],
                  "weekCount": 6
                }
            """.trimIndent(),
            today = today
        ) as MealPlanAiParseResult.Success

        assertEquals(
            PlannedScheduleSpec.Weekdays(
                startDate = today,
                daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY),
                weekCount = 4
            ),
            weekdaysResult.draft.schedule
        )

        val singleDayPastDateClamped = MealPlanAiResponseParser.parse(
            rawOutput = """
                {"description":"Ramen","slot":"DINNER","time":"19:00","mode":"SINGLE_DAY","startDate":"2026-11-01"}
            """.trimIndent(),
            today = today
        ) as MealPlanAiParseResult.Success

        assertEquals(PlannedScheduleSpec.SingleDay(today), singleDayPastDateClamped.draft.schedule)
    }

    @Test
    fun responseParser_returnsFailedOnMalformedOrEmptyJson() {
        assertEquals(MealPlanAiParseResult.Failed, MealPlanAiResponseParser.parse("not json at all", today))
        assertEquals(
            MealPlanAiParseResult.Failed,
            MealPlanAiResponseParser.parse("""{"description":"","slot":null,"time":null,"mode":null}""", today)
        )
    }

    @Test
    fun gemmaPhotoAnalyzer_sharesSingleOwnerEngineForTextOnlyMealPlanParsing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("gemma_plan_test")
        val modelsDir = File(root, "models").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val modelBytes = "fake-litertlm-model".toByteArray()
        val artifact = GemmaModelArtifact(
            id = "test-model",
            displayName = "Test Gemma",
            version = "test",
            license = "Apache-2.0",
            downloadUrl = "https://example.invalid/test.litertlm",
            fileName = "test.litertlm",
            expectedSizeBytes = modelBytes.size.toLong(),
            sha256Hex = MessageDigest.getInstance("SHA-256").digest(modelBytes).joinToString("") { "%02x".format(it) },
            backendKind = NpuVendor.GOOGLE_TENSOR,
            maxNumImages = 3
        )
        File(modelsDir, artifact.fileName).writeBytes(modelBytes)

        val prefs = InMemoryAiPreferencesStore(AiPreferences(installedArtifactId = artifact.id))
        val downloader = GemmaModelDownloader(
            modelsDirectory = lazyOf(modelsDir),
            cacheDirectory = lazyOf(cacheDir),
            preferencesStore = prefs,
            downloadClient = object : ModelDownloadClient {
                override fun enqueue(
                    artifact: GemmaModelArtifact,
                    destinationRelativePath: String,
                    allowMetered: Boolean
                ): Long = 1L

                override fun query(downloadId: Long): SystemDownloadProgress =
                    SystemDownloadProgress(downloadId, SystemDownloadStatus.NOT_FOUND, 0L, 0L)

                override fun remove(downloadId: Long) = Unit
            }
        )

        var openCount = 0
        var lastMaxTokens = -1
        var lastTemperature = -1.0
        var lastImageCount = -1
        val responseQueue = ArrayDeque(
            listOf(
                """{"description":"Sourdough toast","itemType":"FOOD","confidence":"HIGH"}""",
                """
                    {"description":"Overnight oats","slot":"BREAKFAST","time":"07:45",
                    "mode":"SPAN","startDate":"2026-11-23","dayCount":5}
                """.trimIndent()
            )
        )

        val backend = object : PhotoInferenceBackend {
            override fun openEngine(
                artifact: GemmaModelArtifact,
                modelFile: File,
                cacheDir: File
            ): PhotoInferenceEngine {
                openCount += 1
                return object : PhotoInferenceEngine {
                    override suspend fun generate(
                        systemInstruction: String,
                        userPrompt: String,
                        imageJpegs: List<ByteArray>,
                        maxOutputTokens: Int,
                        temperature: Double
                    ): String {
                        lastMaxTokens = maxOutputTokens
                        lastTemperature = temperature
                        lastImageCount = imageJpegs.size
                        return responseQueue.removeFirst()
                    }

                    override fun close() = Unit
                }
            }
        }

        val session = GemmaEngineSession(
            npuCapabilityDetector = object : NpuCapabilityDetector {
                override suspend fun detect(): NpuCapability = NpuCapability.Supported(
                    vendor = NpuVendor.GOOGLE_TENSOR,
                    socModel = "Tensor G5",
                    displayName = "Google Tensor G5",
                    artifactId = artifact.id
                )
            },
            downloader = downloader,
            cacheDirectory = lazyOf(cacheDir),
            backend = backend,
            artifactResolver = { artifact },
            idleUnloadTimeoutMs = 0L,
            engineDispatcher = dispatcher,
            logWarning = { _, _ -> }
        )
        val promptStore = TestAiPromptStore.bundled(dispatcher)
        val analyzer = GemmaPhotoAnalyzer(
            session = session,
            imagePreparer = object : PhotoImagePreparer {
                override suspend fun prepareJpegs(photoFileNames: List<String>, maxImages: Int): List<ByteArray> =
                    listOf(byteArrayOf(1, 2, 3))
            },
            promptStore = promptStore,
            logWarning = { _, _ -> }
        )
        val planParser = GemmaMealPlanParser(session = session, promptStore = promptStore)

        assertTrue(analyzer.isAvailable())
        assertTrue(planParser.isAvailable())
        val photoResult = analyzer.analyze(listOf("meal.enc"))
        assertTrue(photoResult is PhotoAnalysisResult.Success)
        assertEquals(1, openCount)

        val planResult = planParser.parse("maybe overnight oats before work most mornings next week", now)
        assertTrue(planResult is MealPlanAiParseResult.Success)
        // Reuses the same single-owner Engine without reopening!
        assertEquals(1, openCount)
        assertEquals(0, lastImageCount)
        assertEquals(MealPlanAiPrompt.MAX_OUTPUT_TOKENS, lastMaxTokens)
        assertEquals(MealPlanAiPrompt.TEMPERATURE, lastTemperature, 0.0001)

        val draft = (planResult as MealPlanAiParseResult.Success).draft
        assertEquals("Overnight oats", draft.items.single().description)
        assertEquals(EntrySlot.BREAKFAST, draft.slot)
        assertEquals(LocalTime.of(7, 45), draft.plannedTime)
        assertEquals(PlannedScheduleSpec.Span(LocalDate.of(2026, 11, 23), 5), draft.schedule)

        session.unloadAndAwait()
    }
}
