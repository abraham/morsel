package fyi.morsel.ui.sync

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.EntrySlot
import fyi.morsel.data.ItemPhoto
import fyi.morsel.data.ItemType
import fyi.morsel.data.LogEntry
import fyi.morsel.data.LogItem
import fyi.morsel.data.PendingItemPhoto
import fyi.morsel.ui.common.EditorPendingPhoto
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.editor.EditorPhotoCarousel
import fyi.morsel.ui.log.SwipeableDayEntryCard
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncPhotoPlaceholderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val now = Instant.parse("2026-11-27T12:00:00Z")
    private val pendingUuid = "cccccccc-cccc-4ccc-8ccc-ccccccccccc1"

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun dayEntryCard_transitionsFromPendingPlaceholderToDownloadedAndShowsUnavailable() {
        var entry by mutableStateOf(
            LogEntry(
                id = 1L,
                uuid = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1",
                slot = EntrySlot.LUNCH,
                consumedAt = now,
                localDate = LocalDate.of(2026, 11, 27),
                location = null,
                createdAt = now,
                updatedAt = now,
                items = listOf(
                    LogItem(
                        id = 10L,
                        uuid = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbb1",
                        entryId = 1L,
                        position = 0,
                        type = ItemType.FOOD,
                        description = "Soba noodles",
                        createdAt = now,
                        updatedAt = now,
                        photos = emptyList(),
                        pendingPhotos = listOf(
                            PendingItemPhoto(
                                id = 100L,
                                itemId = 10L,
                                uuid = pendingUuid,
                                blobId = "a".repeat(64),
                                position = 0,
                                createdAt = now
                            )
                        )
                    )
                )
            )
        )
        var statusMap by mutableStateOf<Map<String, PendingPhotoUiStatus>>(emptyMap())
        var downloadedUuid: String? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column(modifier = Modifier.padding(16.dp)) {
                    SwipeableDayEntryCard(
                        entry = entry,
                        isToday = true,
                        zoneId = ZoneOffset.UTC,
                        imageLoader = null,
                        swipeEnabled = false,
                        onClick = {},
                        onAddItem = {},
                        onDelete = {},
                        pendingPhotoStates = statusMap,
                        onDownloadPendingPhoto = { uuid ->
                            downloadedUuid = uuid
                            statusMap = mapOf(uuid to PendingPhotoUiStatus.DOWNLOADING)
                        }
                    )
                }
            }
        }

        // 1. Pending state renders calm placeholder tile + "Download photo" button.
        composeRule.onNodeWithContentDescription("Synced photo waiting to download").assertIsDisplayed()
        composeRule.onNodeWithText("Download photo").assertIsDisplayed().performClick()
        assertEquals(pendingUuid, downloadedUuid)
        composeRule.onNodeWithText("Downloading…").assertIsDisplayed()

        // 2. Unavailable state (deleted > 30 days ago).
        statusMap = mapOf(pendingUuid to PendingPhotoUiStatus.UNAVAILABLE)
        composeRule.onNodeWithText("Photo unavailable").assertIsDisplayed()

        // 3. Downloaded state replaces placeholder with real photo thumbnail and clears Download action.
        entry = entry.copy(
            items = listOf(
                entry.items.single().copy(
                    photos = listOf(
                        ItemPhoto(
                            id = 100L,
                            itemId = 10L,
                            fileName = "downloaded.enc",
                            position = 0,
                            createdAt = now,
                            uuid = pendingUuid,
                            blobId = "a".repeat(64)
                        )
                    ),
                    pendingPhotos = emptyList()
                )
            )
        )
        composeRule.onNodeWithContentDescription("Meal photo").assertIsDisplayed()
        composeRule.onNodeWithText("Download photo").assertDoesNotExist()
    }

    @Test
    fun editorPhotoSection_coversPendingDownloadDownloadedAndSixSyncedPhotosNotice() {
        var files by mutableStateOf(listOf("p1.enc", "p2.enc", "p3.enc", "p4.enc", "p5.enc"))
        var pending by mutableStateOf(
            listOf(
                EditorPendingPhoto(uuid = pendingUuid, blobId = "b".repeat(64), status = PendingPhotoUiStatus.PENDING)
            )
        )
        var requestedDownloadUuid: String? = null

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Column(modifier = Modifier.padding(16.dp)) {
                    EditorPhotoCarousel(
                        itemType = ItemType.FOOD,
                        photoFileNames = files,
                        pendingPhotos = pending,
                        imageLoader = null,
                        onViewPhoto = {},
                        onRemovePhoto = { fn -> files = files.filterNot { it == fn } },
                        onDownloadPendingPhoto = { uuid ->
                            requestedDownloadUuid = uuid
                            pending = emptyList()
                            files = files + "p6.enc"
                        },
                        onRemovePendingPhoto = { uuid -> pending = pending.filterNot { it.uuid == uuid } }
                    )
                }
            }
        }

        // 6 synced photos (5 local + 1 pending) shows Section 5.5 step 4 limit notice.
        composeRule.onNodeWithText("6 photos synced · remove one to add more").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(5)
        composeRule.onNodeWithText("Download photo").assertIsDisplayed().performClick()
        assertEquals(pendingUuid, requestedDownloadUuid)

        // After download completes, pending button disappears and all 6 photos remain retained.
        composeRule.onNodeWithText("Download photo").assertDoesNotExist()
        composeRule.onNodeWithText("6 photos synced · remove one to add more").assertIsDisplayed()
    }
}
