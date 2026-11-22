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
    private lateinit var dao: FakeEntryDao
    private lateinit var txRunner: RecordingTransactionRunner
    private lateinit var repository: EntryRepository

    @Before
    fun setUp() {
        clock = MutableClock(Instant.parse("2026-11-21T12:00:00Z"))
        dao = FakeEntryDao()
        txRunner = RecordingTransactionRunner()
        repository = EntryRepository(dao, txRunner, clock)
    }

    @Test
    fun createEntry_trimsDescriptionDefaultsToFoodAndNowWithUuids() = runTest {
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "  Sourdough toast with avocado  "))
        )

        val saved = repository.getEntry(entryId)
        assertNotNull(saved)
        assertNull(saved!!.slot)
        assertEquals(4, UUID.fromString(saved.uuid).version())
        assertEquals(clock.instant(), saved.consumedAt)
        assertNull(saved.location)
        assertEquals(clock.instant(), saved.createdAt)
        assertEquals(clock.instant(), saved.updatedAt)
        assertEquals(1, saved.items.size)

        val item = saved.items.single()
        assertEquals(ItemType.FOOD, item.type)
        assertNull(item.origin)
        assertEquals(4, UUID.fromString(item.uuid).version())
        assertEquals("Sourdough toast with avocado", item.description)
        assertEquals(0, item.position)
        assertTrue(item.photos.isEmpty())
        assertEquals(1, txRunner.transactionCount)
    }

    @Test
    fun createEntry_supportsSlottedMultiItemMixedOriginAndDrinkEntries() = runTest {
        val consumedAt = Instant.parse("2026-11-21T08:30:00Z")
        val location = EntryLocation(label = "Home", source = LocationSource.MANUAL)
        val entryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            consumedAt = consumedAt,
            location = location,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    origin = Origin.HOMEMADE,
                    description = "Granola and yogurt",
                    photoFileNames = listOf("a.enc")
                ),
                NewItemInput(
                    type = ItemType.FOOD,
                    origin = Origin.PRE_MADE,
                    description = "Protein bar"
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    origin = Origin.TAKEOUT,
                    description = "Oat milk latte",
                    photoFileNames = listOf("b.enc")
                )
            )
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(EntrySlot.BREAKFAST, saved.slot)
        assertEquals(consumedAt, saved.consumedAt)
        assertEquals(location, saved.location)
        assertEquals(listOf(0, 1, 2), saved.items.map { it.position })
        assertEquals(listOf(Origin.HOMEMADE, Origin.PRE_MADE, Origin.TAKEOUT), saved.items.map { it.origin })
        assertEquals(listOf(ItemType.FOOD, ItemType.FOOD, ItemType.DRINK), saved.items.map { it.type })
        assertEquals(listOf("a.enc", "b.enc"), saved.allPhotoFileNames)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsEmptyItemsList() = runTest {
        repository.createEntry(items = emptyList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsBlankDescription() = runTest {
        repository.createEntry(items = listOf(NewItemInput(description = "   \n\t  ")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsInvalidUuid() = runTest {
        repository.createEntry(items = listOf(NewItemInput(description = "Toast")), uuid = "not-a-uuid")
    }

    @Test
    fun createEntry_allowsUpToFivePhotosPerItemWithContiguousPositions() = runTest {
        val photos = listOf("a.enc", "b.enc", "c.enc", "d.enc", "e.enc")
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Tapas", photoFileNames = photos))
        )

        val saved = repository.getEntry(entryId)!!.items.single()
        assertEquals(photos, saved.photos.map { it.fileName })
        assertEquals(listOf(0, 1, 2, 3, 4), saved.photos.map { it.position })
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsMoreThanFivePhotos() = runTest {
        repository.createEntry(
            items = listOf(
                NewItemInput(
                    description = "Feast",
                    photoFileNames = listOf("1.enc", "2.enc", "3.enc", "4.enc", "5.enc", "6.enc")
                )
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsDuplicatePhotoFileNamesAcrossItems() = runTest {
        repository.createEntry(
            items = listOf(
                NewItemInput(description = "Ramen", photoFileNames = listOf("same.enc")),
                NewItemInput(description = "Tea", type = ItemType.DRINK, photoFileNames = listOf("same.enc"))
            )
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun createEntry_rejectsBlankPhotoFileName() = runTest {
        repository.createEntry(
            items = listOf(NewItemInput(description = "Ramen", photoFileNames = listOf("valid.enc", "  ")))
        )
    }

    @Test
    fun createEntry_normalizesAndPersistsLocationSnapshot() = runTest {
        val location = EntryLocation(
            label = "  Ritual Coffee Roasters  ",
            address = "  Valencia St, San Francisco  ",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 123456789L,
            source = LocationSource.OSM_SEARCH
        )
        val entryId = repository.createEntry(
            location = location,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Cortado"))
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(
            location.copy(label = "Ritual Coffee Roasters", address = "Valencia St, San Francisco"),
            saved.location
        )
    }

    @Test
    fun createEntry_normalizesBlankLocationAddressToNull() = runTest {
        val entryId = repository.createEntry(
            location = EntryLocation(label = "Home", address = "   ", source = LocationSource.MANUAL),
            items = listOf(NewItemInput(description = "Toast"))
        )

        val saved = repository.getEntry(entryId)!!
        assertEquals(EntryLocation(label = "Home", address = null, source = LocationSource.MANUAL), saved.location)
    }

    @Test
    fun createEntry_rejectsInvalidLocations() = runTest {
        val invalidLocations = listOf(
            EntryLocation(label = "   ", source = LocationSource.MANUAL),
            EntryLocation(
                label = "Half coords",
                latitude = 37.7,
                longitude = null,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Half coords",
                latitude = null,
                longitude = -122.4,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Lat out of range",
                latitude = 91.0,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "Lon out of range",
                latitude = 0.0,
                longitude = -181.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "NaN coord",
                latitude = Double.NaN,
                longitude = 0.0,
                source = LocationSource.OSM_MAP_PIN
            ),
            EntryLocation(
                label = "OSM type without id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.NODE,
                osmId = null,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "OSM id without type",
                latitude = 37.7,
                longitude = -122.4,
                osmType = null,
                osmId = 42L,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "Non-positive OSM id",
                latitude = 37.7,
                longitude = -122.4,
                osmType = OsmElementType.WAY,
                osmId = 0L,
                source = LocationSource.OSM_SEARCH
            ),
            EntryLocation(
                label = "OSM element without coords",
                osmType = OsmElementType.RELATION,
                osmId = 77L,
                source = LocationSource.OSM_SEARCH
            )
        )

        for (invalid in invalidLocations) {
            assertThrows("Expected rejection for $invalid", IllegalArgumentException::class.java) {
                kotlinx.coroutines.runBlocking {
                    repository.createEntry(location = invalid, items = listOf(NewItemInput(description = "Coffee")))
                }
            }
        }
    }

    @Test
    fun updateEntry_preservesUuidsUpdatesSlotLocationItemsAndReportsRemovedPhotos() = runTest {
        val createdAt = clock.instant()
        val entryId = repository.createEntry(
            slot = EntrySlot.LUNCH,
            consumedAt = createdAt,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    origin = Origin.HOMEMADE,
                    description = "Soup",
                    photoFileNames = listOf("p1.enc", "p2.enc")
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    description = "Water",
                    photoFileNames = listOf("p3.enc")
                )
            )
        )
        val original = repository.getEntry(entryId)!!
        val waterItem = original.items[1]

        clock.advance(Duration.ofMinutes(15))
        val updatedAt = clock.instant()
        val newConsumedAt = createdAt.minus(Duration.ofMinutes(30))
        val newLocation = EntryLocation(label = "Cafe", source = LocationSource.MANUAL)

        // Drop Soup (p1, p2 removed), keep Water at position 0 (with p3 + new p4), add new Salad at position 1.
        val result = repository.updateEntry(
            entryId = entryId,
            slot = EntrySlot.DINNER,
            consumedAt = newConsumedAt,
            location = newLocation,
            items = listOf(
                UpdateItemInput(
                    id = waterItem.id,
                    type = ItemType.DRINK,
                    origin = Origin.DINING_OUT,
                    description = "  Iced matcha  ",
                    photoFileNames = listOf("p3.enc", "p4.enc")
                ),
                UpdateItemInput(
                    id = null,
                    type = ItemType.FOOD,
                    origin = Origin.TAKEOUT,
                    description = "Caesar salad"
                )
            )
        )

        assertEquals(listOf("p1.enc", "p2.enc"), result.removedPhotoFileNames)
        val updated = repository.getEntry(entryId)!!
        assertEquals(original.uuid, updated.uuid)
        assertEquals(EntrySlot.DINNER, updated.slot)
        assertEquals(newConsumedAt, updated.consumedAt)
        assertEquals(newLocation, updated.location)
        assertEquals(createdAt, updated.createdAt)
        assertEquals(updatedAt, updated.updatedAt)
        assertEquals(2, updated.items.size)

        val updatedFirst = updated.items[0]
        assertEquals(waterItem.id, updatedFirst.id)
        assertEquals(waterItem.uuid, updatedFirst.uuid)
        assertEquals(0, updatedFirst.position)
        assertEquals(Origin.DINING_OUT, updatedFirst.origin)
        assertEquals("Iced matcha", updatedFirst.description)
        assertEquals(listOf("p3.enc", "p4.enc"), updatedFirst.photos.map { it.fileName })
        assertEquals(createdAt, updatedFirst.photos[0].createdAt)
        assertEquals(updatedAt, updatedFirst.photos[1].createdAt)

        val addedSecond = updated.items[1]
        assertEquals(1, addedSecond.position)
        assertEquals(Origin.TAKEOUT, addedSecond.origin)
        assertEquals("Caesar salad", addedSecond.description)
    }

    @Test
    fun updateEntry_leavesPhotoRowsUntouchedWhenPhotosAreUnchanged() = runTest {
        val entryId = repository.createEntry(
            items = listOf(NewItemInput(description = "Lunch", photoFileNames = listOf("p1.enc", "p2.enc")))
        )
        val existingItem = repository.getEntry(entryId)!!.items.single()
        val photoIdsBefore = existingItem.photos.map { it.id }

        val result = repository.updateEntry(
            entryId = entryId,
            slot = null,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(
                UpdateItemInput(
                    id = existingItem.id,
                    type = ItemType.FOOD,
                    description = "Bigger lunch",
                    photoFileNames = listOf("p1.enc", "p2.enc")
                )
            )
        )

        assertEquals(photoIdsBefore, repository.getEntry(entryId)!!.items.single().photos.map { it.id })
        assertTrue(result.removedPhotoFileNames.isEmpty())
        assertEquals("Bigger lunch", repository.getEntry(entryId)!!.items.single().description)
    }

    @Test(expected = NoSuchElementException::class)
    fun updateEntry_throwsWhenEntryDoesNotExist() = runTest {
        repository.updateEntry(
            entryId = 999L,
            slot = null,
            consumedAt = clock.instant(),
            location = null,
            items = listOf(UpdateItemInput(description = "Ghost item"))
        )
    }

    @Test
    fun appendItemToEntry_addsItemAtNextPositionAndUpdatesTimestamp() = runTest {
        val entryId = repository.createEntry(
            slot = EntrySlot.BREAKFAST,
            items = listOf(NewItemInput(description = "Granola"))
        )
        clock.advance(Duration.ofMinutes(5))

        repository.appendItemToEntry(
            entryId = entryId,
            item = NewItemInput(type = ItemType.DRINK, origin = Origin.HOMEMADE, description = "Black coffee")
        )

        val updated = repository.getEntry(entryId)!!
        assertEquals(clock.instant(), updated.updatedAt)
        assertEquals(listOf("Granola", "Black coffee"), updated.items.map { it.description })
        assertEquals(listOf(0, 1), updated.items.map { it.position })
    }

    @Test
    fun observeEntries_ordersByConsumedAtDescending() = runTest {
        val breakfast = Instant.parse("2026-11-21T07:00:00Z")
        val coffee = Instant.parse("2026-11-21T09:00:00Z")
        val lunch = Instant.parse("2026-11-21T12:30:00Z")
        val snack = Instant.parse("2026-11-21T15:00:00Z")

        repository.createEntry(consumedAt = lunch, items = listOf(NewItemInput(description = "Lunch")))
        repository.createEntry(consumedAt = breakfast, items = listOf(NewItemInput(description = "Breakfast")))
        repository.createEntry(
            consumedAt = coffee,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Espresso"))
        )
        repository.createEntry(consumedAt = snack, items = listOf(NewItemInput(description = "Snack")))

        assertEquals(
            listOf("Snack", "Lunch", "Espresso", "Breakfast"),
            repository.observeEntries().first().map { it.items.single().description }
        )
    }

    @Test
    fun deleteAndRestoreEntry_preservesSlotLocationItemsOriginsUuidsAndPhotos() = runTest {
        val consumedAt = Instant.parse("2026-11-21T11:15:00Z")
        val location = EntryLocation(
            label = "Pho Place",
            address = "Main St",
            latitude = 41.8781,
            longitude = -87.6298,
            osmType = OsmElementType.NODE,
            osmId = 555L,
            source = LocationSource.OSM_SEARCH
        )
        val entryId = repository.createEntry(
            slot = EntrySlot.DINNER,
            consumedAt = consumedAt,
            location = location,
            items = listOf(
                NewItemInput(
                    type = ItemType.FOOD,
                    origin = Origin.DINING_OUT,
                    description = "Pho",
                    photoFileNames = listOf("pho1.enc", "pho2.enc")
                ),
                NewItemInput(
                    type = ItemType.DRINK,
                    origin = Origin.DINING_OUT,
                    description = "Iced tea"
                )
            )
        )

        val deleted = repository.deleteEntry(entryId)
        assertNotNull(deleted)
        assertNull(repository.getEntry(entryId))
        assertTrue(repository.getAllReferencedPhotoFileNames().isEmpty())

        val restoredId = repository.restoreEntry(deleted!!)
        val restored = repository.getEntry(restoredId)!!
        assertEquals(deleted, restored)
        assertEquals(setOf("pho1.enc", "pho2.enc"), repository.getAllReferencedPhotoFileNames())
    }

    @Test
    fun getRecentLocations_deduplicatesByOsmOrNormalizedLabelAndOrdersMostRecentFirst() = runTest {
        val osmCafeOlder = EntryLocation(
            label = "Cafe Old Name",
            latitude = 37.75645,
            longitude = -122.42142,
            osmType = OsmElementType.NODE,
            osmId = 100L,
            source = LocationSource.OSM_SEARCH
        )
        val osmCafeNewer = osmCafeOlder.copy(label = "Cafe New Name")
        val homeLower = EntryLocation(label = "home", source = LocationSource.MANUAL)
        val homeTitle = EntryLocation(label = "Home", source = LocationSource.MANUAL)

        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T08:00:00Z"),
            location = homeLower,
            items = listOf(NewItemInput(description = "Breakfast"))
        )
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T09:00:00Z"),
            location = osmCafeOlder,
            items = listOf(NewItemInput(description = "Coffee 1"))
        )
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T18:00:00Z"),
            location = homeTitle,
            items = listOf(NewItemInput(description = "Dinner"))
        )
        repository.createEntry(
            consumedAt = Instant.parse("2026-11-21T19:00:00Z"),
            location = osmCafeNewer,
            items = listOf(NewItemInput(description = "Coffee 2"))
        )

        val recent = repository.getRecentLocations()
        assertEquals(listOf("Cafe New Name", "Home"), recent.map { it.label })
        assertEquals(listOf("Cafe New Name"), repository.getRecentLocations(limit = 1).map { it.label })
    }

    @Test
    fun savedPlaces_crudWorksAndDoesNotMutateHistoricalEntrySnapshots() = runTest {
        val placeId = repository.savePlace(label = "  Home  ", address = "  ")
        val savedPlace = repository.getSavedPlace(placeId)!!
        assertEquals("Home", savedPlace.label)
        assertNull(savedPlace.address)

        val entryId = repository.createEntry(
            location = EntryLocation(
                label = savedPlace.label,
                address = savedPlace.address,
                source = LocationSource.SAVED_PLACE
            ),
            items = listOf(NewItemInput(description = "Oatmeal"))
        )

        clock.advance(Duration.ofMinutes(10))
        repository.updateSavedPlace(placeId = placeId, label = "Old Apartment", address = "Oak St")
        assertEquals("Old Apartment", repository.getSavedPlace(placeId)!!.label)
        assertEquals("Home", repository.getEntry(entryId)!!.location!!.label)

        assertTrue(repository.deleteSavedPlace(placeId))
        assertNull(repository.getSavedPlace(placeId))
        assertEquals("Home", repository.getEntry(entryId)!!.location!!.label)
    }

    @Test
    fun draft_persistsSlotLocationMultiItemsAndSweepDeletesOnlyExpiredDrafts() = runTest {
        val location =
            EntryLocation(label = "Park", latitude = 40.78, longitude = -73.96, source = LocationSource.OSM_MAP_PIN)
        val draft = EntryDraft(
            id = "old",
            entryId = null,
            slot = EntrySlot.LUNCH,
            consumedAt = clock.instant(),
            initialConsumedAt = clock.instant(),
            location = location,
            items = listOf(
                EntryDraftItem(type = ItemType.FOOD, origin = Origin.HOMEMADE, description = "Sandwich"),
                EntryDraftItem(type = ItemType.DRINK, description = "Tea", photoFileNames = listOf("tea.enc"))
            )
        )
        repository.saveDraft(draft)
        clock.advance(EntryRepository.ABANDONED_DRAFT_MIN_AGE)
        repository.saveDraft(draft.copy(id = "recent"))

        assertEquals(1, repository.sweepAbandonedDrafts())

        assertNull(repository.getDraft("old"))
        val kept = repository.getDraft("recent")!!
        assertEquals(EntrySlot.LUNCH, kept.slot)
        assertEquals(location, kept.location)
        assertEquals(2, kept.items.size)
        assertEquals(Origin.HOMEMADE, kept.items[0].origin)
        assertEquals(listOf("tea.enc"), kept.items[1].photoFileNames)
    }

    @Test
    fun hasFoodConsumedBetween_matchesOnlyFoodInRangeAndNotifiesFoodCallback() = runTest {
        var foodChangeCount = 0
        val repo = EntryRepository(
            entryDao = dao,
            transactionRunner = txRunner,
            clock = clock,
            externalScope = this,
            onFoodItemsChanged = { foodChangeCount += 1 }
        )

        val drinkTime = Instant.parse("2026-11-21T11:30:00Z")
        val drinkEntryId = repo.createEntry(
            consumedAt = drinkTime,
            items = listOf(NewItemInput(type = ItemType.DRINK, description = "Latte"))
        )
        assertEquals(0, foodChangeCount)
        assertFalse(
            repo.hasFoodConsumedBetween(
                Instant.parse("2026-11-21T10:30:00Z"),
                Instant.parse("2026-11-21T12:15:00Z")
            )
        )

        val foodTime = Instant.parse("2026-11-21T11:15:00Z")
        val foodEntryId = repo.createEntry(
            consumedAt = foodTime,
            items = listOf(NewItemInput(type = ItemType.FOOD, description = "Toast"))
        )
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

        // Updating a drink-only entry without touching food does not fire the food callback.
        val drinkItemId = repo.getEntry(drinkEntryId)!!.items.single().id
        repo.updateEntry(
            entryId = drinkEntryId,
            slot = null,
            consumedAt = drinkTime,
            location = null,
            items = listOf(UpdateItemInput(id = drinkItemId, type = ItemType.DRINK, description = "Iced latte"))
        )
        assertEquals(1, foodChangeCount)

        // Deleting and restoring a food entry fires the callback each time.
        val deleted = repo.deleteEntry(foodEntryId)!!
        assertEquals(2, foodChangeCount)
        repo.restoreEntry(deleted)
        assertEquals(3, foodChangeCount)
    }
}
