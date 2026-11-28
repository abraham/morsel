package fyi.morsel.ui.log

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import fyi.morsel.data.ItemType
import fyi.morsel.data.PendingItemPhoto
import fyi.morsel.ui.common.PendingPhotoUiStatus
import fyi.morsel.ui.theme.MorselTheme
import java.time.Instant
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MealPhotoCarouselTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun mealPhotoCarousel_exposesSingleAndMultiPhotoAccessibilityDescriptions() {
        var photos by mutableStateOf<List<LogCarouselPhoto>>(
            listOf(LogCarouselPhoto.Local(ItemType.DRINK, "d1.enc"))
        )

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface(modifier = Modifier.padding(16.dp)) {
                    MealPhotoCarousel(
                        photos = photos,
                        imageLoader = null,
                        preferredItemWidth = 220.dp,
                        itemHeight = 160.dp,
                        itemShape = MaterialTheme.shapes.large
                    )
                }
            }
        }

        composeRule.onNodeWithContentDescription("Drink photo").assertIsDisplayed()

        composeRule.runOnIdle {
            photos = listOf(
                LogCarouselPhoto.Local(ItemType.FOOD, "p1.enc"),
                LogCarouselPhoto.Local(ItemType.FOOD, "p2.enc"),
                LogCarouselPhoto.Local(ItemType.DRINK, "d1.enc")
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Meal photo, plus 2 more").assertIsDisplayed()
    }

    @Test
    fun pendingCarouselAndDownloadActionRow_coverPendingDownloadingAndUnavailableStates() {
        val pendingPhoto = PendingItemPhoto(
            id = 1L,
            uuid = "pending-1",
            itemId = 10L,
            blobId = "b".repeat(64),
            position = 0,
            createdAt = Instant.parse("2026-11-22T12:00:00Z")
        )
        var status by mutableStateOf(PendingPhotoUiStatus.PENDING)
        var downloadRequested = false

        composeRule.setContent {
            MorselTheme(dynamicColor = false) {
                Surface {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MealPhotoCarousel(
                            photos = listOf(LogCarouselPhoto.Pending(status)),
                            imageLoader = null,
                            preferredItemWidth = 220.dp,
                            itemHeight = 160.dp,
                            itemShape = MaterialTheme.shapes.large
                        )
                        PendingPhotoDownloadActionRow(
                            pendingPhoto = pendingPhoto,
                            status = status,
                            onDownload = {
                                downloadRequested = true
                                status = PendingPhotoUiStatus.DOWNLOADING
                            }
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithContentDescription("Synced photo waiting to download").assertIsDisplayed()
        composeRule.onNodeWithText("Download photo").assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertTrue(downloadRequested)
        composeRule.onNodeWithText("Downloading…").assertIsDisplayed().assertIsNotEnabled()

        composeRule.runOnIdle { status = PendingPhotoUiStatus.UNAVAILABLE }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Synced photo unavailable").assertIsDisplayed()
        composeRule.onNodeWithText("Photo unavailable").assertIsDisplayed()
    }
}
