package fyi.morsel.data

import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ItemRepositoryTest {
    private lateinit var clock: MutableClock
    private lateinit var dao: FakeItemDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var repository: ItemRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        dao = FakeItemDao()
        txRunner = RecordingTransactionRunner()
        repository = ItemRepository(dao, txRunner, clock)
    }

    @Test
    fun createItem_trimsDescriptionDefaultsToFoodAndNowWithUuid() = runTest {
        val itemId = repository.createItem(description = "  Sourdough toast with avocado  ")

        val saved = repository.getItem(itemId)
        assertNotNull(saved)
        assertEquals(ItemType.FOOD, saved!!.type)
        assertEquals(4, UUID.fromString(saved.uuid).version())
        assertEquals("Sourdough toast with avocado", saved.description)
        assertEquals(clock.instant(), saved.consumedAt)
        assertNull(saved.location)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
        assertTrue(saved.photos.isEmpty())
        assertEquals(1, txRunner.transactionCount)
    }

    @Test
    fun createItem_supportsDrinksAndExplicitConsumedAt() = runTest {
        val consumedAt = Instant.parse("2026-11-21T08:30:00Z")
        val itemId = repository.createItem(
            type = ItemType.DRINK,
            description = "Oat milk latte",
            consumedAt = consumedAt
        )

        val saved = repository.getItem(itemId)!!
        assertEquals(ItemType.DRINK, saved.type)
        assertEquals(consumedAt, saved.consumedAt)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createItem_rejectsBlankDescription() = runTest {
        repository.createItem(description = "   \n\t  ")
    }

    @Test(expected = IllegalArgumentException::class)
    fun createItem_rejectsInvalidUuid() = runTest {
        repository.createItem(description = "Toast", uuid = "not-a-uuid")
    }

    @Test
    fun createItem_allowsUpToFivePhotosWithContiguousPositions() = runTest {
        val photos = listOf("a.enc", "b.enc", "c.enc", "d.enc", "e.enc")
        val itemId = repository.createItem(description = "Tapas", photoFileNames = photos)

        val saved = repository.getItem(itemId)!!
        assertEquals(photos, saved.photos.map { it.fileName })
        assertEquals(listOf(0, 1, 2, 3, 4), saved.photos.map { it.position })
    }

    @Test(expected = IllegalArgumentException::class)
    fun createItem_rejectsMoreThanFivePhotos() = runTest {
        repository.createItem(
            description = "Feast",
            photoFileNames = listOf("1.enc", "2.enc", "3.enc", "4.enc", "5.enc", "6.enc")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createItem_rejectsDuplicatePhotoFileNames() = runTest {
        repository.createItem(
            description = "Ramen",
            photoFileNames = listOf("same.enc", "same.enc")
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createItem_rejectsBlankPhotoFileName() = runTest {
        repository.createItem(
            description = "Ramen",
            photoFileNames = listOf("valid.enc", "  ")
        )
    }

    @Test
    fun createItem_normalizesAndPersistsLocationSnapshot() = runTest {
        val location = ItemLocation(
            label = "  Ritual Coffee Roasters  ",
            address = "  Valencia St, San Francisco  ",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 123456789L,
            source = LocationSource.OSM_SEARCH
        )
        val itemId = repository.createItem(
            type = ItemType.DRINK,
            description = "Cortado",
            location = location
        )

        val saved = repository.getItem(itemId)!!
        assertEquals(
            location.copy(label = "Ritual Coffee Roasters", address = "Valencia St, San Francisco"),
            saved.location
        )
    }

    @Test
    fun createItem_normalizesBlankLocationAddressToNull() = runTest {
        val itemId = repository.createItem(
            description = "Toast",
            location = ItemLocation(label = "Home", address = "   ", source = LocationSource.MANUAL)
        )

        val saved = repository.getItem(itemId)!!
        assertEquals(ItemLocation(label = "Home", address = null, source = LocationSource.MANUAL), saved.location)
    }

    @Test
    fun createItem_rejectsInvalidLocations() = runTest {
        val invalidLocations = listOf(
            ItemLocation(label = "   ", source = LocationSource.MANUAL),
            ItemLocation(label = "Half coords", latitude = 37.7, longitude = null, source = LocationSource.OSM_MAP_PIN),
            ItemLocation(
                label = "Half coords",
                latitude = null,
                longitude = -122.4,
                source = LocationSource.OSM_MAP_PIN
            ),
            ItemLocation(
                label = "Lat out of range",
                latitude = 91.0,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            ItemLocation(
                label = "Lon out of range",
                latitude = 0.0,
                longitude = -181.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            ItemLocation(
                label = "NaN coord",
                latitude = Double.NaN,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            ItemLocation(
                label = "OSM type without id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.NODE,
                osmId = null,
                source = LocationSource.OSM_SEARCH
            ),
            ItemLocation(
                label = "OSM id without type",
                latitude = 37.7,
                longitude = -122.4,
                osmType = null,
                osmId = 42L,
                source = LocationSource.OSM_SEARCH
            ),
            ItemLocation(
                label = "Non-positive OSM id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.WAY,
                osmId = 0L,
                source = LocationSource.OSM_SEARCH
            ),
            ItemLocation(
                label = "OSM element without coords",
                osmType = OsmElementType.RELATION,
                osmId = 77L,
                source = LocationSource.OSM_SEARCH
            )
        )

        for (invalid in invalidLocations) {
            assertThrows("Expected rejection for $invalid", IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking {
                    repository.createItem(description = "Coffee", location = invalid)
                }
            }
        }
    }

    @Test
    fun updateItem_preservesUuidUpdatesTypeLocationAndPhotosAndReportsRemovedFiles() = runTest {
        val createdAt = clock.instant()
        val itemId = repository.createItem(
            type = ItemType.FOOD,
            description = "Lunch",
            consumedAt = createdAt,
            photoFileNames = listOf("p1.enc", "p2.enc", "p3.enc")
        )
        val originalUuid = repository.getItem(itemId)!!.uuid

        clock.advance(Duration.ofMinutes(15))
        val updatedAt = clock.instant()
        val newConsumedAt = createdAt.minus(Duration.ofMinutes(30))
        val newLocation = ItemLocation(label = "Cafe", source = LocationSource.MANUAL)

        val result = repository.updateItem(
            itemId = itemId,
            type = ItemType.DRINK,
            description = "  Iced matcha  ",
            consumedAt = newConsumedAt,
            location = newLocation,
            photoFileNames = listOf("p3.enc", "p4.enc")
        )

        assertEquals(listOf("p1.enc", "p2.enc"), result.removedPhotoFileNames)
        val updated = repository.getItem(itemId)!!
        assertEquals(originalUuid, updated.uuid)
        assertEquals(ItemType.DRINK, updated.type)
        assertEquals("Iced matcha", updated.description)
        assertEquals(newConsumedAt, updated.consumedAt)
        assertEquals(newLocation, updated.location)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(updatedAt, updated.updatedAt)
        assertEquals(listOf("p3.enc", "p4.enc"), updated.photos.map { it.fileName })
        assertEquals(listOf(0, 1), updated.photos.map { it.position })
        assertEquals(createdAt, updated.photos[0].createdAt)
        assertEquals(updatedAt, updated.photos[1].createdAt)
        assertEquals(2, txRunner.transactionCount)
    }

    @Test
    fun updateItem_leavesPhotoRowsUntouchedWhenPhotosAreUnchanged() = runTest {
        val itemId = repository.createItem(description = "Lunch", photoFileNames = listOf("p1.enc", "p2.enc"))
        val photoIdsBefore = repository.getItem(itemId)!!.photos.map { it.id }

        val result = repository.updateItem(
            itemId = itemId,
            type = ItemType.FOOD,
            description = "Bigger lunch",
            consumedAt = clock.instant(),
            photoFileNames = listOf("p1.enc", "p2.enc")
        )

        // Re-inserting would assign new row ids; unchanged rows keep theirs.
        assertEquals(photoIdsBefore, repository.getItem(itemId)!!.photos.map { it.id })
        assertTrue(result.removedPhotoFileNames.isEmpty())
        assertEquals("Bigger lunch", repository.getItem(itemId)!!.description)
    }

    @Test(expected = NoSuchElementException::class)
    fun updateItem_throwsWhenItemDoesNotExist() = runTest {
        repository.updateItem(
            itemId = 999L,
            type = ItemType.FOOD,
            description = "Ghost item",
            consumedAt = clock.instant(),
            photoFileNames = emptyList()
        )
    }

    @Test
    fun removePhoto_compactsPositionsAndBumpsUpdatedAt() = runTest {
        val createdAt = clock.instant()
        val itemId = repository.createItem(
            description = "Salad",
            photoFileNames = listOf("first.enc", "second.enc", "third.enc")
        )

        clock.advance(Duration.ofMinutes(5))
        val removed = repository.removePhoto(itemId, "first.enc")
        assertTrue(removed)

        val updated = repository.getItem(itemId)!!
        assertEquals(listOf("second.enc", "third.enc"), updated.photos.map { it.fileName })
        assertEquals(listOf(0, 1), updated.photos.map { it.position })
        assertEquals(createdAt, updated.createdAt)
        assertEquals(clock.instant(), updated.updatedAt)

        clock.advance(Duration.ofMinutes(5))
        val notFound = repository.removePhoto(itemId, "missing.enc")
        assertFalse(notFound)
        assertEquals(updated.updatedAt, repository.getItem(itemId)!!.updatedAt)
    }

    @Test
    fun observeItems_ordersByConsumedAtDescendingAndFiltersByType() = runTest {
        val breakfast = Instant.parse("2026-11-21T07:00:00Z")
        val coffee = Instant.parse("2026-11-21T09:00:00Z")
        val lunch = Instant.parse("2026-11-21T12:30:00Z")
        val snack = Instant.parse("2026-11-21T15:00:00Z")

        repository.createItem(type = ItemType.FOOD, description = "Lunch", consumedAt = lunch)
        repository.createItem(type = ItemType.FOOD, description = "Breakfast", consumedAt = breakfast)
        repository.createItem(type = ItemType.DRINK, description = "Espresso", consumedAt = coffee)
        repository.createItem(type = ItemType.FOOD, description = "Snack", consumedAt = snack)

        assertEquals(
            listOf("Snack", "Lunch", "Espresso", "Breakfast"),
            repository.observeItems().first().map { it.description }
        )
        assertEquals(
            listOf("Snack", "Lunch", "Breakfast"),
            repository.observeItems(ItemType.FOOD).first().map { it.description }
        )
        assertEquals(
            listOf("Espresso"),
            repository.observeItems(ItemType.DRINK).first().map { it.description }
        )
    }

    @Test
    fun deleteAndRestoreItem_preservesUuidTypeLocationTimestampsAndPhotos() = runTest {
        val consumedAt = Instant.parse("2026-11-21T11:15:00Z")
        val location = ItemLocation(
            label = "Pho Place",
            address = "Main St",
            latitude = 41.8781,
            longitude = -87.6298,
            osmType = OsmElementType.NODE,
            osmId = 555L,
            source = LocationSource.OSM_SEARCH
        )
        val itemId = repository.createItem(
            type = ItemType.FOOD,
            description = "Pho",
            consumedAt = consumedAt,
            location = location,
            photoFileNames = listOf("pho1.enc", "pho2.enc")
        )

        val deleted = repository.deleteItem(itemId)
        assertNotNull(deleted)
        assertNull(repository.getItem(itemId))
        assertTrue(repository.getAllReferencedPhotoFileNames().isEmpty())

        val restoredId = repository.restoreItem(deleted!!)
        val restored = repository.getItem(restoredId)!!
        assertEquals(deleted.id, restored.id)
        assertEquals(deleted.uuid, restored.uuid)
        assertEquals(deleted.type, restored.type)
        assertEquals(deleted.description, restored.description)
        assertEquals(deleted.consumedAt, restored.consumedAt)
        assertEquals(deleted.location, restored.location)
        assertEquals(deleted.createdAt, restored.createdAt)
        assertEquals(deleted.updatedAt, restored.updatedAt)
        assertEquals(listOf("pho1.enc", "pho2.enc"), restored.photos.map { it.fileName })
        assertEquals(setOf("pho1.enc", "pho2.enc"), repository.getAllReferencedPhotoFileNames())
    }

    @Test
    fun getRecentLocations_deduplicatesByOsmOrNormalizedLabelAndOrdersMostRecentFirst() = runTest {
        val osmCafeOlder = ItemLocation(
            label = "Cafe Old Name",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 100L,
            source = LocationSource.OSM_SEARCH
        )
        val osmCafeNewer = osmCafeOlder.copy(label = "Cafe New Name")
        val homeLower = ItemLocation(label = "home", source = LocationSource.MANUAL)
        val homeTitle = ItemLocation(label = "Home", source = LocationSource.MANUAL)

        repository.createItem(
            description = "Breakfast",
            consumedAt = Instant.parse("2026-11-21T08:00:00Z"),
            location = homeLower
        )
        repository.createItem(
            description = "Coffee 1",
            consumedAt = Instant.parse("2026-11-21T09:00:00Z"),
            location = osmCafeOlder
        )
        repository.createItem(
            description = "Dinner",
            consumedAt = Instant.parse("2026-11-21T18:00:00Z"),
            location = homeTitle
        )
        repository.createItem(
            description = "Coffee 2",
            consumedAt = Instant.parse("2026-11-21T19:00:00Z"),
            location = osmCafeNewer
        )

        val recent = repository.getRecentLocations()
        assertEquals(listOf("Cafe New Name", "Home"), recent.map { it.label })
        assertEquals(listOf("Cafe New Name"), repository.getRecentLocations(limit = 1).map { it.label })
    }

    @Test
    fun savedPlaces_crudWorksAndDoesNotMutateHistoricalItemSnapshots() = runTest {
        val placeId = repository.savePlace(label = "  Home  ", address = "  ")
        val savedPlace = repository.getSavedPlace(placeId)!!
        assertEquals("Home", savedPlace.label)
        assertNull(savedPlace.address)

        val itemId = repository.createItem(
            description = "Oatmeal",
            location = ItemLocation(
                label = savedPlace.label,
                address = savedPlace.address,
                source = LocationSource.SAVED_PLACE
            )
        )

        clock.advance(Duration.ofMinutes(10))
        repository.updateSavedPlace(placeId = placeId, label = "Old Apartment", address = "Oak St")
        assertEquals("Old Apartment", repository.getSavedPlace(placeId)!!.label)
        assertEquals("Home", repository.getItem(itemId)!!.location!!.label)

        assertTrue(repository.deleteSavedPlace(placeId))
        assertNull(repository.getSavedPlace(placeId))
        assertEquals("Home", repository.getItem(itemId)!!.location!!.label)
    }

    @Test
    fun draft_persistsTypeAndLocationAndSweepDeletesOnlyExpiredDrafts() = runTest {
        val location =
            ItemLocation(label = "Park", latitude = 40.78, longitude = -73.96, source = LocationSource.OSM_MAP_PIN)
        val draft = ItemDraft(
            id = "old",
            itemId = null,
            type = ItemType.DRINK,
            description = "Tea",
            consumedAt = clock.instant(),
            initialConsumedAt = clock.instant(),
            location = location
        )
        repository.saveDraft(draft)
        clock.advance(ItemRepository.ABANDONED_DRAFT_MIN_AGE)
        repository.saveDraft(draft.copy(id = "recent"))

        assertEquals(1, repository.sweepAbandonedDrafts())

        assertNull(repository.getDraft("old"))
        val kept = repository.getDraft("recent")!!
        assertEquals(ItemType.DRINK, kept.type)
        assertEquals("Tea", kept.description)
        assertEquals(location, kept.location)
    }

    @Test
    fun hasFoodConsumedBetween_matchesOnlyFoodInRangeAndNotifiesFoodCallback() = runTest {
        var foodChangeCount = 0
        val repo = ItemRepository(
            itemDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            externalScope = this,
            onFoodItemsChanged = { foodChangeCount += 1 }
        )

        val drinkTime = Instant.parse("2026-11-21T11:30:00Z")
        val drinkId = repo.createItem(type = ItemType.DRINK, description = "Latte", consumedAt = drinkTime)
        assertEquals(0, foodChangeCount)
        assertFalse(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        val foodTime = Instant.parse("2026-11-21T11:15:00Z")
        val foodId = repo.createItem(type = ItemType.FOOD, description = "Toast", consumedAt = foodTime)
        assertEquals(1, foodChangeCount)
        assertTrue(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )
        assertFalse(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T11:16:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        // Updating a drink without touching food does not fire the food callback.
        repo.updateItem(drinkId, ItemType.DRINK, "Iced latte", drinkTime, null, emptyList())
        assertEquals(1, foodChangeCount)

        // Deleting and restoring a food item fires the callback each time.
        val deleted = repo.deleteItem(foodId)!!
        assertEquals(2, foodChangeCount)
        repo.restoreItem(deleted)
        assertEquals(3, foodChangeCount)
    }
}
