package fyi.morsel.screenshots

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import fyi.morsel.data.EntryLocation
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemType
import fyi.morsel.data.LocationSource
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PlannedEntry
import fyi.morsel.data.PlannedEntryItem
import fyi.morsel.data.PlannedItemInput
import fyi.morsel.data.Preparation
import fyi.morsel.data.WeekDayDraft
import fyi.morsel.data.WeekPlanDraft
import fyi.morsel.data.WeekSlotDraft
import fyi.morsel.data.WeekSlotSeedSource
import fyi.morsel.data.ai.AiModelCatalog
import fyi.morsel.data.ai.AiPreferences
import fyi.morsel.data.ai.ModelDownloadState
import fyi.morsel.data.ai.NpuCapability
import fyi.morsel.data.ai.NpuVendor
import fyi.morsel.data.autocomplete.BundledAssetFoodCatalogSource
import fyi.morsel.data.balance.DayBalanceSummary
import fyi.morsel.data.balance.MealBalanceCalculator
import fyi.morsel.data.balance.MealBalanceEngine
import fyi.morsel.data.balance.MealBalanceParser
import fyi.morsel.data.balance.SlotBalanceSummary
import fyi.morsel.data.sync.SyncCadence
import fyi.morsel.ui.balance.DayBalanceBottomSheet
import fyi.morsel.ui.editor.EditorCallbacks
import fyi.morsel.ui.editor.EditorItemUiState
import fyi.morsel.ui.editor.EditorScreen
import fyi.morsel.ui.editor.EditorUiState
import fyi.morsel.ui.log.CalendarProjector
import fyi.morsel.ui.log.CalendarZoomLevel
import fyi.morsel.ui.log.LogCallbacks
import fyi.morsel.ui.log.LogScreen
import fyi.morsel.ui.log.LogUiState
import fyi.morsel.ui.plan.PlanNextWeekCallbacks
import fyi.morsel.ui.plan.PlanNextWeekScreen
import fyi.morsel.ui.plan.PlanNextWeekUiState
import fyi.morsel.ui.plan.WeekSlotKey
import fyi.morsel.ui.settings.AiSettingsScreen
import fyi.morsel.ui.settings.AiSettingsUiState
import fyi.morsel.ui.sync.SyncHubStatus
import fyi.morsel.ui.sync.SyncPairedDeviceItem
import fyi.morsel.ui.sync.SyncSettingsScreen
import fyi.morsel.ui.sync.SyncSettingsUiState
import fyi.morsel.ui.theme.MorselTheme
import java.io.File
import java.io.FileOutputStream
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Captures deterministic light and dark screenshots of Morsel's feature screens for the marketing
 * site (`apps/web/src/assets/screenshots/`).
 *
 * Skipped during regular `connectedDebugAndroidTest` runs unless the instrumentation argument
 * `captureMarketingScreenshots=true` is passed (see `scripts/capture-marketing-screenshots.sh`).
 */
@RunWith(AndroidJUnit4::class)
class MarketingScreenshotCaptureTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun captureFeatureScreenshots() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(
            "Pass -Pandroid.testInstrumentationRunnerArguments.captureMarketingScreenshots=true to capture.",
            args.getString(ARG_CAPTURE_ENABLED).equals("true", ignoreCase = true)
        )

        val context = composeRule.activity.applicationContext
        val parser = runBlocking {
            val engine = MealBalanceEngine(BundledAssetFoodCatalogSource(context))
            engine.warmUp()
            engine.parser.value
        }

        val outputDir = File(context.getExternalFilesDir(null), OUTPUT_DIR_NAME).apply {
            deleteRecursively()
            mkdirs()
        }

        composeRule.activityRule.scenario.onActivity { activity ->
            activity.enableEdgeToEdge()
        }

        val fixtures = buildFixtures(parser)
        val specs = buildCaptureSpecs(fixtures, parser)
        var activeSpec by mutableStateOf<CaptureSpec?>(null)

        composeRule.setContent {
            val spec = activeSpec
            if (spec != null) {
                key(spec.fileName) {
                    MorselTheme(darkTheme = spec.darkTheme, dynamicColor = false) {
                        spec.content()
                    }
                }
            }
        }

        for (spec in specs) {
            composeRule.runOnUiThread {
                activeSpec = spec
            }
            composeRule.waitForIdle()
            SystemClock.sleep(spec.settleDelayMs)
            composeRule.waitForIdle()

            val screenshot = captureCroppedViewport()
            val destination = File(outputDir, "${spec.fileName}.png")
            FileOutputStream(destination).use { out ->
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            screenshot.recycle()
        }
    }

    private fun captureCroppedViewport(): Bitmap {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val fullBitmap = checkNotNull(automation.takeScreenshot()) { "UiAutomation returned null screenshot" }
        var cropLeft = 0
        var cropTop = 0
        var cropRight = 0
        var cropBottom = 0
        composeRule.runOnUiThread {
            val rootInsets = composeRule.activity.window.decorView.rootWindowInsets
            if (rootInsets != null) {
                val bars = rootInsets.getInsets(
                    WindowInsets.Type.statusBars() or
                        WindowInsets.Type.navigationBars() or
                        WindowInsets.Type.displayCutout()
                )
                cropLeft = bars.left
                cropTop = bars.top
                cropRight = bars.right
                cropBottom = bars.bottom
            }
        }
        val width = (fullBitmap.width - cropLeft - cropRight).coerceAtLeast(1)
        val height = (fullBitmap.height - cropTop - cropBottom).coerceAtLeast(1)
        val cropped = Bitmap.createBitmap(fullBitmap, cropLeft, cropTop, width, height)
        if (cropped !== fullBitmap) {
            fullBitmap.recycle()
        }
        return cropped
    }

    private fun buildCaptureSpecs(fixtures: ScreenshotFixtures, parser: MealBalanceParser): List<CaptureSpec> =
        listOf(false to "light", true to "dark").flatMap { (darkTheme, suffix) ->
            listOf(
                CaptureSpec(
                    fileName = "feature-logging-$suffix",
                    darkTheme = darkTheme
                ) {
                    EditorScreen(
                        uiState = fixtures.editorUiState,
                        clock = Clock.fixed(LUNCH_INSTANT, ZoneOffset.UTC),
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        canAddFromCamera = true,
                        callbacks = EditorCallbacks()
                    )
                },
                CaptureSpec(
                    fileName = "feature-calendar-log-$suffix",
                    darkTheme = darkTheme
                ) {
                    LogScreen(
                        uiState = fixtures.logUiState,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        callbacks = LogCallbacks(
                            onOpenMeals = {},
                            onOpenShoppingList = {}
                        )
                    )
                },
                CaptureSpec(
                    fileName = "feature-meal-planning-$suffix",
                    darkTheme = darkTheme
                ) {
                    PlanNextWeekScreen(
                        uiState = fixtures.planNextWeekUiState,
                        callbacks = PlanNextWeekCallbacks(),
                        balanceParser = parser,
                        showSaveAndShop = true
                    )
                },
                CaptureSpec(
                    fileName = "feature-meal-balance-$suffix",
                    darkTheme = darkTheme,
                    settleDelayMs = 700L
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        LogScreen(
                            uiState = fixtures.logUiState,
                            zoneId = ZoneOffset.UTC,
                            imageLoader = null,
                            callbacks = LogCallbacks(
                                onOpenMeals = {},
                                onOpenShoppingList = {}
                            )
                        )
                        DayBalanceBottomSheet(
                            summary = fixtures.todayDayBalance,
                            onOpenAbout = {},
                            onDismiss = {}
                        )
                    }
                },
                CaptureSpec(
                    fileName = "feature-on-device-ai-$suffix",
                    darkTheme = darkTheme
                ) {
                    AiSettingsScreen(
                        uiState = fixtures.aiSettingsUiState,
                        onDownloadClick = {},
                        onConfirmMeteredDownload = {},
                        onDismissMeteredDialog = {},
                        onCancelDownload = {},
                        onWifiOnlyChange = {},
                        onAutoDescribeChange = {},
                        onRequestDeleteModel = {},
                        onConfirmDeleteModel = {},
                        onDismissDeleteDialog = {},
                        onNavigateBack = {}
                    )
                },
                CaptureSpec(
                    fileName = "feature-device-sync-$suffix",
                    darkTheme = darkTheme
                ) {
                    SyncSettingsScreen(
                        uiState = fixtures.syncSettingsUiState,
                        today = TODAY,
                        zoneId = ZoneOffset.UTC,
                        onSetUpWebDav = {},
                        onJoinExistingVault = {},
                        onSyncNow = {},
                        onPairAnotherDevice = {},
                        onCadenceSelected = {},
                        onWifiOnlyPhotosChanged = {},
                        onOpenWebDavServer = {},
                        onOpenRecoveryPhrase = {},
                        onRekeyVault = {},
                        onTurnOffSync = {},
                        onDeleteRemoteData = {},
                        onNavigateBack = {}
                    )
                }
            )
        }

    private fun buildFixtures(parser: MealBalanceParser): ScreenshotFixtures {
        val lunchEntry = sampleEntry(
            id = 3L,
            slot = EntrySlot.LUNCH,
            consumedAt = LUNCH_INSTANT,
            location = EntryLocation(label = "Home", source = LocationSource.SAVED_PLACE),
            items = listOf(
                sampleItem(
                    id = 31L,
                    entryId = 3L,
                    position = 0,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Grilled salmon, brown rice, steamed broccoli, and mixed greens",
                    consumedAt = LUNCH_INSTANT
                ),
                sampleItem(
                    id = 32L,
                    entryId = 3L,
                    position = 1,
                    type = ItemType.DRINK,
                    preparation = null,
                    description = "Sparkling water with lemon",
                    consumedAt = LUNCH_INSTANT
                )
            )
        )
        val coffeeEntry = sampleEntry(
            id = 2L,
            slot = null,
            consumedAt = COFFEE_INSTANT,
            location = EntryLocation(label = "Neighborhood Coffee", source = LocationSource.SAVED_PLACE),
            items = listOf(
                sampleItem(
                    id = 21L,
                    entryId = 2L,
                    position = 0,
                    type = ItemType.DRINK,
                    preparation = null,
                    description = "Oat milk cortado",
                    consumedAt = COFFEE_INSTANT
                )
            )
        )
        val breakfastEntry = sampleEntry(
            id = 1L,
            slot = EntrySlot.BREAKFAST,
            consumedAt = BREAKFAST_INSTANT,
            location = null,
            items = listOf(
                sampleItem(
                    id = 11L,
                    entryId = 1L,
                    position = 0,
                    type = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Oatmeal with blueberries, strawberries, and Greek yogurt",
                    consumedAt = BREAKFAST_INSTANT
                )
            )
        )
        val entries = listOf(lunchEntry, coffeeEntry, breakfastEntry)

        val plannedDinner = PlannedEntry(
            id = 101L,
            uuid = "00000000-0000-4000-8000-000000000101",
            plannedDate = TODAY,
            slot = EntrySlot.DINNER,
            plannedTime = LocalTime.of(18, 30),
            createdAt = BREAKFAST_INSTANT,
            updatedAt = BREAKFAST_INSTANT,
            items = listOf(
                PlannedEntryItem(
                    id = 1001L,
                    plannedEntryId = 101L,
                    position = 0,
                    type = ItemType.FOOD,
                    description = "Roasted chickpea and farro salad with spinach"
                )
            )
        )
        val plannedEntries = listOf(plannedDinner)

        val todayDayBalance = MealBalanceCalculator.evaluateDayEntries(
            date = TODAY,
            dayEntries = entries,
            parser = parser
        )
        val entryBalances = entries.associate { entry ->
            entry.id to MealBalanceCalculator.evaluateEntry(entry, parser)
        }
        val plannedBalances = plannedEntries.associate { plan ->
            plan.id to MealBalanceCalculator.evaluatePlannedEntry(plan, parser)
        }

        val rawDaySections = CalendarProjector.buildDaySections(
            entries = entries,
            today = TODAY,
            zoneId = ZoneOffset.UTC,
            includeEmptyTodayAnchor = true,
            plannedEntries = plannedEntries
        )
        val enrichedDaySections = rawDaySections.map { section ->
            section.copy(
                dayBalance = todayDayBalance,
                entryBalances = entryBalances,
                plannedBalances = plannedBalances
            )
        }
        val logUiState = LogUiState(
            isLoading = false,
            today = TODAY,
            zoomLevel = CalendarZoomLevel.DAY,
            anchorDate = TODAY,
            showTypeFilter = true,
            hasAnyItems = true,
            activeShoppingListUncheckedCount = 8,
            daySections = enrichedDaySections,
            weekSections = CalendarProjector.buildWeekSections(
                entries = entries,
                today = TODAY,
                zoneId = ZoneOffset.UTC,
                firstDayOfWeek = DayOfWeek.SUNDAY,
                includeEmptyCurrentWeek = true,
                plannedEntries = plannedEntries
            ),
            monthSections = CalendarProjector.buildMonthSections(
                entries = entries,
                today = TODAY,
                zoneId = ZoneOffset.UTC,
                firstDayOfWeek = DayOfWeek.SUNDAY,
                plannedEntries = plannedEntries
            )
        )

        val editorUiState = EditorUiState(
            isEditMode = false,
            isLoading = false,
            slot = EntrySlot.LUNCH,
            consumedAt = LUNCH_INSTANT,
            location = null,
            items = listOf(
                EditorItemUiState(
                    localId = 0,
                    itemType = ItemType.FOOD,
                    preparation = Preparation.HOMEMADE,
                    description = "Grilled salmon, brown rice, steamed broccoli, and mixed greens"
                ),
                EditorItemUiState(
                    localId = 1,
                    itemType = ItemType.DRINK,
                    description = "Sparkling water with lemon"
                )
            ),
            liveBalanceSummary = entryBalances.getValue(lunchEntry.id),
            hasUnsavedChanges = true
        )

        val planNextWeekUiState = buildPlanNextWeekUiState(parser)

        val tensorArtifact = AiModelCatalog.ALL_ARTIFACTS.first { it.backendKind == NpuVendor.GOOGLE_TENSOR }
        val aiSettingsUiState = AiSettingsUiState(
            isLoading = false,
            capability = NpuCapability.Supported(
                vendor = NpuVendor.GOOGLE_TENSOR,
                socModel = "Tensor G5",
                displayName = "Google Tensor G5 NPU",
                artifactId = tensorArtifact.id
            ),
            artifact = tensorArtifact,
            preferences = AiPreferences(wifiOnlyDownload = true, autoDescribePhotos = true),
            downloadState = ModelDownloadState.Ready(
                artifactId = tensorArtifact.id,
                modelFile = File("/data/local/tmp/${tensorArtifact.fileName}")
            )
        )

        val syncSettingsUiState = SyncSettingsUiState(
            enabled = true,
            hubStatus = SyncHubStatus.Synced(SYNCED_INSTANT.toEpochMilli()),
            webDavHost = "files.example.com",
            cadence = SyncCadence.EVERY_6_HOURS,
            wifiOnlyPhotos = true,
            recoveryPhraseBackedUp = true,
            pairedDevices = listOf(
                SyncPairedDeviceItem(
                    deviceId = "pixel-10",
                    displayName = "Pixel 10 Pro",
                    isThisDevice = true,
                    lastSyncedAtEpochMs = SYNCED_INSTANT.toEpochMilli()
                ),
                SyncPairedDeviceItem(
                    deviceId = "pixel-tablet",
                    displayName = "Pixel Tablet",
                    isThisDevice = false,
                    lastSyncedAtEpochMs = SYNCED_INSTANT.minusSeconds(25 * 60).toEpochMilli()
                )
            )
        )

        return ScreenshotFixtures(
            editorUiState = editorUiState,
            logUiState = logUiState,
            todayDayBalance = todayDayBalance,
            planNextWeekUiState = planNextWeekUiState,
            aiSettingsUiState = aiSettingsUiState,
            syncSettingsUiState = syncSettingsUiState
        )
    }

    private fun buildPlanNextWeekUiState(parser: MealBalanceParser): PlanNextWeekUiState {
        val weekStart = LocalDate.of(2026, 11, 30)
        val menus = listOf(
            Triple(
                "Oatmeal with blueberries, strawberries, and Greek yogurt",
                "Grilled salmon, brown rice, steamed broccoli, and mixed greens",
                "Roasted chickpea, spinach, and tomato farro salad"
            ),
            Triple(
                "Greek yogurt with berries, banana, and granola",
                "Turkey avocado wrap with spinach and mixed greens",
                "Lentil vegetable soup, carrots, and whole wheat sourdough"
            ),
            Triple(
                "Scrambled eggs, spinach, tomatoes, and whole grain toast",
                "Quinoa bowl with roasted vegetables, kale, and tofu",
                "Baked cod, brown rice, broccoli, and green beans"
            )
        )
        val slotBalances = LinkedHashMap<WeekSlotKey, SlotBalanceSummary>()
        val dayBalances = LinkedHashMap<LocalDate, DayBalanceSummary>()

        val days = (0L..6L).map { offset ->
            val date = weekStart.plusDays(offset)
            val menu = menus.getOrNull(offset.toInt())
            val breakfastItems = if (menu != null) {
                listOf(
                    PlannedItemInput(ItemType.FOOD, menu.first),
                    PlannedItemInput(ItemType.DRINK, "Black coffee")
                )
            } else {
                emptyList()
            }
            val lunchItems = if (menu != null) {
                listOf(PlannedItemInput(ItemType.FOOD, menu.second))
            } else {
                emptyList()
            }
            val dinnerItems = if (menu != null) {
                listOf(PlannedItemInput(ItemType.FOOD, menu.third))
            } else {
                emptyList()
            }
            val slots = mapOf(
                EntrySlot.BREAKFAST to WeekSlotDraft(
                    date = date,
                    slot = EntrySlot.BREAKFAST,
                    items = breakfastItems,
                    source = if (breakfastItems.isNotEmpty()) {
                        WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                    } else {
                        WeekSlotSeedSource.EMPTY
                    }
                ),
                EntrySlot.LUNCH to WeekSlotDraft(
                    date = date,
                    slot = EntrySlot.LUNCH,
                    items = lunchItems,
                    source = if (lunchItems.isNotEmpty()) {
                        WeekSlotSeedSource.PREVIOUS_WEEK_LOGGED
                    } else {
                        WeekSlotSeedSource.EMPTY
                    }
                ),
                EntrySlot.DINNER to WeekSlotDraft(
                    date = date,
                    slot = EntrySlot.DINNER,
                    items = dinnerItems,
                    source = if (dinnerItems.isNotEmpty()) {
                        WeekSlotSeedSource.USER_EDITED
                    } else {
                        WeekSlotSeedSource.EMPTY
                    }
                )
            )
            if (menu != null) {
                val plannedForDay = slots.values.mapIndexed { idx, slotDraft ->
                    val planId = offset * 10L + idx + 1L
                    val plan = PlannedEntry(
                        id = planId,
                        uuid = "00000000-0000-4000-8000-%012d".format(planId),
                        plannedDate = date,
                        slot = slotDraft.slot,
                        createdAt = BREAKFAST_INSTANT,
                        updatedAt = BREAKFAST_INSTANT,
                        items = slotDraft.items.mapIndexed { itemIdx, input ->
                            PlannedEntryItem(
                                id = planId * 10 + itemIdx,
                                plannedEntryId = planId,
                                position = itemIdx,
                                type = input.type,
                                description = input.description
                            )
                        }
                    )
                    slotBalances[WeekSlotKey(date, slotDraft.slot)] =
                        MealBalanceCalculator.evaluatePlannedEntry(plan, parser)
                    plan
                }
                val syntheticEntries = plannedForDay.map { plan ->
                    sampleEntry(
                        id = plan.id,
                        slot = plan.slot,
                        consumedAt = date.atTime(plan.slot.defaultTime).toInstant(ZoneOffset.UTC),
                        location = null,
                        items = plan.items.map { item ->
                            sampleItem(
                                id = item.id,
                                entryId = plan.id,
                                position = item.position,
                                type = item.type,
                                preparation = null,
                                description = item.description,
                                consumedAt = date.atTime(plan.slot.defaultTime).toInstant(ZoneOffset.UTC)
                            )
                        }
                    )
                }
                dayBalances[date] = MealBalanceCalculator.evaluateDayEntries(date, syntheticEntries, parser)
            }
            WeekDayDraft(date = date, isEditable = true, slots = slots)
        }

        return PlanNextWeekUiState(
            isLoading = false,
            today = TODAY,
            firstDayOfWeek = DayOfWeek.MONDAY,
            currentWeekStart = LocalDate.of(2026, 11, 23),
            targetWeekStart = weekStart,
            draft = WeekPlanDraft(weekStart, sourceWeeksBack = 1, days = days),
            hasUnsavedChanges = true,
            balanceHighlightsEnabled = true,
            dayBalances = dayBalances,
            slotBalances = slotBalances
        )
    }

    private fun sampleEntry(
        id: Long,
        slot: EntrySlot?,
        consumedAt: Instant,
        location: EntryLocation?,
        items: List<LogItem>
    ): LogEntry = LogEntry(
        id = id,
        uuid = "00000000-0000-4000-8000-%012d".format(id),
        slot = slot,
        consumedAt = consumedAt,
        localDate = consumedAt.atZone(ZoneOffset.UTC).toLocalDate(),
        location = location,
        createdAt = consumedAt,
        updatedAt = consumedAt,
        items = items
    )

    private fun sampleItem(
        id: Long,
        entryId: Long,
        position: Int,
        type: ItemType,
        preparation: Preparation?,
        description: String,
        consumedAt: Instant
    ): LogItem = LogItem(
        id = id,
        uuid = "00000000-0000-4000-9000-%012d".format(id),
        entryId = entryId,
        position = position,
        type = type,
        preparation = preparation,
        description = description,
        createdAt = consumedAt,
        updatedAt = consumedAt,
        photos = emptyList()
    )

    private data class CaptureSpec(
        val fileName: String,
        val darkTheme: Boolean,
        val settleDelayMs: Long = 350L,
        val content: @Composable () -> Unit
    )

    private data class ScreenshotFixtures(
        val editorUiState: EditorUiState,
        val logUiState: LogUiState,
        val todayDayBalance: DayBalanceSummary,
        val planNextWeekUiState: PlanNextWeekUiState,
        val aiSettingsUiState: AiSettingsUiState,
        val syncSettingsUiState: SyncSettingsUiState
    )

    private companion object {
        const val ARG_CAPTURE_ENABLED = "captureMarketingScreenshots"
        const val OUTPUT_DIR_NAME = "marketing-screenshots"
        val TODAY: LocalDate = LocalDate.of(2026, 11, 28)
        val BREAKFAST_INSTANT: Instant = Instant.parse("2026-11-28T08:05:00Z")
        val COFFEE_INSTANT: Instant = Instant.parse("2026-11-28T09:10:00Z")
        val LUNCH_INSTANT: Instant = Instant.parse("2026-11-28T12:35:00Z")
        val SYNCED_INSTANT: Instant = Instant.parse("2026-11-28T12:30:00Z")
    }
}
